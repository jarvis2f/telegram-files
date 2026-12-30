package telegram.files.security.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.ResponseType;
import com.nimbusds.oauth2.sdk.Scope;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;
import io.vertx.core.json.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Blocking provider operations run on a worker. No provider token is persisted. */
final class OidcClient {
    static final int TTL_SECONDS = 300;
    private static final Duration TIMEOUT = Duration.ofSeconds(6);
    private static final Set<JWSAlgorithm> ALGORITHMS = Set.of(JWSAlgorithm.RS256, JWSAlgorithm.PS256,
            JWSAlgorithm.ES256, JWSAlgorithm.ES384);
    private final OidcSettings settings;
    private final Clock clock;
    private final Transport transport;
    private final Map<String, Attempt> pending = new HashMap<>();
    private int discovering;

    interface Transport { String send(HttpRequest request) throws Exception; }
    record Start(URI location, String binding) {
        @Override public String toString() { return "Start[redacted]"; }
    }
    record Attempt(String bindingDigest, Nonce nonce, CodeVerifier verifier, URI token, URI keys, long expires) {
        @Override public String toString() { return "Attempt[redacted]"; }
    }

    String providerName() { return settings.providerName(); }

    OidcClient(OidcSettings settings) {
        this(settings, Clock.systemUTC(), transport());
    }

    OidcClient(OidcSettings settings, Clock clock, Transport transport) {
        this.settings = settings;
        this.clock = clock;
        this.transport = transport;
    }

    private static Transport transport() {
        var client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
        return request -> {
            var response = client.send(request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8), 512 * 1024));
            if (response.statusCode() != 200) throw new IOException("Provider request failed");
            return response.body();
        };
    }

    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json");
    }

    private URI endpoint(JsonObject metadata, String name) {
        URI endpoint = OidcSettings.https(metadata.getString(name, ""));
        if (!settings.issuer().getRawAuthority().equalsIgnoreCase(endpoint.getRawAuthority())) {
            throw new IllegalArgumentException("Provider endpoint must share the issuer origin");
        }
        return endpoint;
    }

    Start start() throws Exception {
        synchronized (pending) {
            long now = clock.millis();
            pending.values().removeIf(attempt -> attempt.expires() <= now);
            if (pending.size() + discovering >= 256) throw new IllegalStateException("Too many pending logins");
            discovering++;
        }
        try {
            return discover();
        } finally {
            synchronized (pending) {
                discovering--;
            }
        }
    }

    private Start discover() throws Exception {
        String issuer = settings.issuer().toString();
        URI discovery = URI.create(issuer.replaceFirst("/$", "") + "/.well-known/openid-configuration");
        JsonObject metadata = new JsonObject(transport.send(request(discovery).GET().build()));
        if (!issuer.equals(metadata.getString("issuer"))) throw new IllegalArgumentException("Unexpected issuer");
        URI authorization = endpoint(metadata, "authorization_endpoint");
        URI token = endpoint(metadata, "token_endpoint");
        URI keys = endpoint(metadata, "jwks_uri");
        String binding = SecurityTokenCodec.randomToken(32);
        var state = new State(SecurityTokenCodec.randomToken(32));
        var nonce = new Nonce(SecurityTokenCodec.randomToken(32));
        var verifier = new CodeVerifier();
        URI location = new AuthenticationRequest.Builder(new ResponseType("code"), new Scope("openid"),
                settings.client(), settings.callback()).endpointURI(authorization).state(state).nonce(nonce)
                .codeChallenge(verifier, CodeChallengeMethod.S256).build().toURI();
        synchronized (pending) {
            pending.put(state.getValue(), new Attempt(SecurityTokenCodec.digest(binding), nonce, verifier,
                    token, keys, clock.millis() + TTL_SECONDS * 1000L));
        }
        return new Start(location, binding);
    }

    Attempt consume(String state, String binding) {
        synchronized (pending) {
            Attempt attempt = pending.get(state);
            if (attempt == null || !SecurityTokenCodec.matches(binding, attempt.bindingDigest())) return null;
            return pending.remove(state);
        }
    }

    boolean verify(Attempt attempt, String code, String responseIssuer) throws Exception {
        if (attempt.expires() <= clock.millis() || code == null || code.isBlank()
                || (responseIssuer != null && !settings.issuer().toString().equals(responseIssuer))) return false;
        var grant = new AuthorizationCodeGrant(new AuthorizationCode(code), settings.callback(), attempt.verifier());
        var auth = new ClientSecretBasic(settings.client(), settings.secret());
        var exchange = new TokenRequest(attempt.token(), auth, grant, null).toHTTPRequest();
        var post = request(attempt.token()).header("Authorization", exchange.getAuthorization())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(exchange.getBody())).build();
        var response = new JsonObject(transport.send(post));
        if (response.containsKey("error")) return false;
        var token = SignedJWT.parse(response.getString("id_token"));
        JWSAlgorithm algorithm = token.getHeader().getAlgorithm();
        if (!ALGORITHMS.contains(algorithm)) return false;
        var keys = JWKSet.parse(transport.send(request(attempt.keys()).GET().build()));
        var validator = new IDTokenValidator(new Issuer(settings.issuer().toString()), settings.client(), algorithm, keys);
        validator.setMaxClockSkew(30);
        var claims = validator.validate(token, attempt.nonce());
        var jwt = token.getJWTClaimsSet();
        String clientId = settings.client().getValue();
        String azp = jwt.getStringClaim("azp");
        return settings.subject().equals(claims.getSubject().getValue())
                && jwt.getAudience().equals(java.util.List.of(clientId))
                && (azp == null || clientId.equals(azp))
                && (jwt.getNotBeforeTime() == null || jwt.getNotBeforeTime().getTime() <= clock.millis() + 30_000)
                && jwt.getIssueTime().getTime() >= attempt.expires() - TTL_SECONDS * 1000L - 30_000;
    }
}
