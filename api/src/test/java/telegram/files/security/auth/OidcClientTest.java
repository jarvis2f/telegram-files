package telegram.files.security.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.pkce.CodeChallenge;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.jdbcclient.JDBCConnectOptions;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.ext.web.Router;
import io.vertx.sqlclient.PoolOptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import telegram.files.HttpVerticle;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OidcClientTest {
    private static final String ISSUER = "https://id.example.org";
    private static final String CALLBACK = "https://files.example.org/api/auth/oidc/callback";
    private static final Map<String, String> ENV = Map.of("OIDC_ENABLED", "true", "OIDC_ISSUER", ISSUER,
            "OIDC_REDIRECT_URI", CALLBACK, "OIDC_CLIENT_ID", "files", "OIDC_CLIENT_SECRET", "test-secret",
            "OIDC_ADMIN_SUBJECT", "owner");
    private static RSASSASigner signer;
    private static String keys;
    private final JsonObject metadata = JsonObject.of("issuer", ISSUER, "authorization_endpoint", ISSUER + "/authorize",
            "token_endpoint", ISSUER + "/token", "jwks_uri", ISSUER + "/keys");
    private String nonce;
    private Consumer<JWTClaimsSet.Builder> change = _ -> {};
    private int exchanges;
    private final OidcClient client = new OidcClient(OidcSettings.from(ENV, true), Clock.systemUTC(), this::send);

    @BeforeAll static void setup() throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("test").generate();
        signer = new RSASSASigner(key);
        keys = new JWKSet(key.toPublicJWK()).toString();
    }

    private String send(HttpRequest request) throws Exception {
        return switch (request.uri().getPath()) {
            case "/.well-known/openid-configuration" -> metadata.encode();
            case "/keys" -> keys;
            case "/token" -> {
                exchanges++;
                assertTrue(request.headers().firstValue("Authorization").orElseThrow().startsWith("Basic "));
                assertEquals("POST", request.method());
                var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("files").subject("owner")
                        .claim("nonce", nonce).issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(120)));
                change.accept(claims);
                var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
                token.sign(signer);
                yield JsonObject.of("id_token", token.serialize()).encode();
            }
            default -> throw new AssertionError("Unexpected endpoint");
        };
    }

    private static String param(URI uri, String name) {
        for (String part : uri.getRawQuery().split("&")) {
            if (part.startsWith(name + "=")) return URLDecoder.decode(part.substring(name.length() + 1), StandardCharsets.UTF_8);
        }
        throw new AssertionError("Missing " + name);
    }

    @Test
    void exposesOnlyTheOptionalLabelWhenSignInIsAvailable() {
        var env = new java.util.HashMap<>(ENV);
        var generic = JsonObject.of("required", false, "oidcEnabled", true);
        assertEquals(generic, new OidcRoutes(client).bootstrapStatus(false));
        env.put("OIDC_PROVIDER_NAME", "   ");
        assertNull(OidcSettings.from(env, true).providerName());
        env.put("OIDC_PROVIDER_NAME", "  Pocket ID  ");
        var routes = new OidcRoutes(new OidcClient(OidcSettings.from(env, true)));
        assertEquals(generic.copy().put("oidcProviderName", "Pocket ID"), routes.bootstrapStatus(false));
        assertEquals(JsonObject.of("required", true, "oidcEnabled", false), routes.bootstrapStatus(true));
        assertEquals(JsonObject.of("required", false, "oidcEnabled", false), new OidcRoutes(null).bootstrapStatus(false));
    }

    @Test
    void validatesThePublicLabelBeforeTrimmingAndCountsUnicodeCodePoints() {
        var env = new java.util.HashMap<>(ENV);
        String limit = "🔑".repeat(64);
        env.put("OIDC_PROVIDER_NAME", " " + limit + " ");
        assertEquals(limit, OidcSettings.from(env, true).providerName());
        for (String invalid : java.util.List.of(limit + "x", "id\n", "\tname", "a\u007fb", "a\u2028b")) {
            env.put("OIDC_PROVIDER_NAME", invalid);
            var error = assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
            assertFalse(error.getMessage().contains(invalid));
        }
    }

    @Test void disabledAndInvalidSettings() {
        assertNull(OidcSettings.from(Map.of(), false));
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(ENV, false));
        assertFalse(OidcSettings.from(ENV, true).toString().contains("test-secret"));
        for (String value : new String[]{"http://id.example.org", ISSUER + "?x", "https://foo@id.example.org",
                ISSUER + "#x", "https://bad host"}) {
            assertThrows(IllegalArgumentException.class, () -> OidcSettings.https(value));
        }
        var env = new java.util.HashMap<>(ENV);
        env.put("OIDC_CLIENT_SECRET_FILE", "unused");
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
        env.remove("OIDC_CLIENT_SECRET_FILE");
        env.remove("OIDC_ADMIN_SUBJECT");
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
    }

    @Test void secretFileMustBeReadableAndNonEmpty(@TempDir Path directory) throws Exception {
        var env = new java.util.HashMap<>(ENV);
        env.remove("OIDC_CLIENT_SECRET");
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
        Path file = directory.resolve("secret");
        env.put("OIDC_CLIENT_SECRET_FILE", file.toString());
        var missing = assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
        assertFalse(missing.getMessage().contains(file.toString()));
        Files.writeString(file, "  \n");
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true));
        Files.writeString(file, "fixture-secret\r\n");
        assertEquals("fixture-secret", OidcSettings.from(env, true).secret().getValue());
    }

    @Test void invalidConfigurationFailsBeforeDiscovery() {
        for (var entry : Map.of("OIDC_ENABLED", "yes", "OIDC_REDIRECT_URI", CALLBACK + "/extra",
                "OIDC_CLIENT_ID", " files", "OIDC_ADMIN_SUBJECT", " ").entrySet()) {
            var env = new java.util.HashMap<>(ENV);
            env.put(entry.getKey(), entry.getValue());
            assertThrows(IllegalArgumentException.class, () -> OidcSettings.from(env, true), entry.getKey());
        }
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.https("https:/missing-host"));
        assertThrows(IllegalArgumentException.class, () -> OidcSettings.https(ISSUER + "/a/../b"));
    }

    @Test void pendingLoginsAreBoundedAndExpiredEntriesAreReclaimed() throws Exception {
        Clock clock = mock(Clock.class);
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var timed = new OidcClient(OidcSettings.from(ENV, true), clock, request -> {
            requests.incrementAndGet();
            return send(request);
        });
        var first = timed.start();
        for (int i = 1; i < 256; i++) timed.start();
        assertThrows(IllegalStateException.class, timed::start);
        assertEquals(256, requests.get());
        when(clock.millis()).thenReturn(OidcClient.TTL_SECONDS * 1000L);
        var next = timed.start();
        assertNull(timed.consume(param(first.location(), "state"), first.binding()));
        assertNotNull(timed.consume(param(next.location(), "state"), next.binding()));
        assertEquals(0, exchanges);
    }

    @Test void providerErrorStopsBeforeKeyLookup() throws Exception {
        var provider = new OidcClient(OidcSettings.from(ENV, true), Clock.systemUTC(), request -> {
            assertNotEquals("/keys", request.uri().getPath());
            return request.uri().getPath().equals("/token")
                    ? JsonObject.of("error", "invalid_grant").encode() : send(request);
        });
        var start = provider.start();
        var attempt = provider.consume(param(start.location(), "state"), start.binding());
        assertFalse(provider.verify(attempt, "code", ISSUER));
    }

    @Test void expiresStateAndHandlesProviderOutages() throws Exception {
        Clock clock = org.mockito.Mockito.mock(Clock.class);
        org.mockito.Mockito.when(clock.millis()).thenReturn(0L, 0L, 300_000L);
        var timed = new OidcClient(OidcSettings.from(ENV, true), clock, this::send);
        var start = timed.start();
        assertFalse(timed.verify(timed.consume(param(start.location(), "state"), start.binding()), "code", null));
        assertEquals(0, exchanges);
        var unavailable = new OidcClient(OidcSettings.from(ENV, true), Clock.systemUTC(),
                _ -> { throw new java.io.IOException("offline"); });
        assertThrows(java.io.IOException.class, unavailable::start);
    }

    @Test void discoveryCannotRedirectCredentials() {
        for (String key : new String[]{"issuer", "authorization_endpoint", "token_endpoint", "jwks_uri"}) {
            String previous = metadata.getString(key);
            metadata.put(key, "https://other.example.org");
            assertThrows(IllegalArgumentException.class, client::start);
            metadata.put(key, previous);
        }
        assertEquals(0, exchanges);
    }

    @Test void bindsBrowserStateAndRejectsReplay() throws Exception {
        var start = client.start();
        URI uri = start.location();
        assertEquals(CALLBACK, param(uri, "redirect_uri"));
        assertEquals("openid", param(uri, "scope"));
        assertEquals("S256", param(uri, "code_challenge_method"));
        assertEquals(43, param(uri, "code_challenge").length());
        assertFalse(uri.toString().contains("test-secret"));
        nonce = param(uri, "nonce");
        String state = param(uri, "state");
        assertNull(client.consume("other", start.binding()));
        assertNull(client.consume(state, "other"));
        assertEquals(0, exchanges);
        var attempt = client.consume(state, start.binding());
        assertEquals(param(uri, "code_challenge"),
                CodeChallenge.compute(CodeChallengeMethod.S256, attempt.verifier()).getValue());
        assertTrue(client.verify(attempt, "code", ISSUER));
        assertNull(client.consume(state, start.binding()));
        assertEquals(1, exchanges);
    }

    @Test void rejectsUntrustedClaimsAndSignature() throws Exception {
        for (Consumer<JWTClaimsSet.Builder> mutate : java.util.List.<Consumer<JWTClaimsSet.Builder>>of(
                b -> b.subject("other"), b -> b.audience("other"), b -> b.issuer("other"),
                b -> b.claim("nonce", "wrong"), b -> b.claim("azp", "other"),
                b -> b.expirationTime(new Date(0)), b -> b.issueTime(new Date(0)),
                b -> b.notBeforeTime(Date.from(Instant.now().plusSeconds(3600))))) {
            change = mutate;
            assertRejected(client);
        }
        change = _ -> {};
        var other = new RSAKeyGenerator(2048).keyID("test").generate();
        assertRejected(new OidcClient(OidcSettings.from(ENV, true), Clock.systemUTC(), req ->
                req.uri().getPath().equals("/keys") ? new JWKSet(other.toPublicJWK()).toString() : send(req)));
    }

    private void assertRejected(OidcClient provider) throws Exception {
        var start = provider.start();
        nonce = param(start.location(), "nonce");
        try {
            assertFalse(provider.verify(provider.consume(param(start.location(), "state"), start.binding()), "code", null));
        } catch (com.nimbusds.jose.proc.BadJOSEException expected) {
            // Signature, issuer, audience and nonce failures are raised by Nimbus.
        }
    }

    @Test void rejectsIssuerMixupAndCancellationBeforeTokenExchange() throws Exception {
        for (String code : new String[]{null, "code"}) {
            var start = client.start();
            String state = param(start.location(), "state");
            var attempt = client.consume(state, start.binding());
            assertFalse(client.verify(attempt, code, code == null ? ISSUER : "https://other.example.org"));
            assertNull(client.consume(state, start.binding()));
        }
        assertEquals(0, exchanges);
    }

    @Test void invalidBrowserRequestsNeverIssueSessions() throws Exception {
        Vertx vertx = Vertx.vertx();
        try (var browser = HttpClient.newHttpClient()) {
            Router router = Router.router(vertx);
            var service = mock(AdminAuthService.class);
            when(service.denyOidcLogin()).thenReturn(Future.failedFuture("denied"));
            new OidcRoutes(client).register(router, vertx, _ -> true, service,
                    (ctx, _) -> ctx.response().putHeader("X-Test-Session", "unexpected"));
            var server = vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1")
                    .toCompletionStage().toCompletableFuture().get();
            String base = "http://127.0.0.1:" + server.actualPort() + "/auth/oidc/";
            assertError(browser, HttpRequest.newBuilder(URI.create(base + "start"))
                    .header("Sec-Fetch-Site", "cross-site").build());
            assertError(browser, HttpRequest.newBuilder(URI.create(base + "callback?state=x&code=y")).build());
            for (String query : new String[]{"&state=duplicate", "&iss=a&iss=b", "&code=a&code=b",
                    "&error=access_denied&code=ok"}) {
                var start = client.start();
                String state = param(start.location(), "state");
                var request = HttpRequest.newBuilder(URI.create(base + "callback?state=" + state + query))
                        .header("Cookie", "__Host-tf_oidc=" + start.binding()).build();
                var response = assertError(browser, request);
                if (query.startsWith("&state=") || query.startsWith("&iss=")) {
                    assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
                } else {
                    assertTrue(response.headers().firstValue("Set-Cookie").orElseThrow()
                            .toLowerCase(java.util.Locale.ROOT).contains("max-age=0"));
                }
            }
            metadata.remove("token_endpoint");
            assertError(browser, HttpRequest.newBuilder(URI.create(base + "start")).build());
            verify(service, times(2)).denyOidcLogin();
            verify(service, never()).loginWithOidc();
            assertEquals(0, exchanges);
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get();
        }
    }

    private static HttpResponse<Void> assertError(HttpClient browser, HttpRequest request) throws Exception {
        var response = browser.send(request, HttpResponse.BodyHandlers.discarding());
        assertEquals(303, response.statusCode());
        assertEquals("/?oidc=error", response.headers().firstValue("Location").orElseThrow());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElseThrow());
        assertTrue(response.headers().firstValue("X-Test-Session").isEmpty());
        return response;
    }

    @Test void routesUseSeparateLaxCookieAndOnlyIssueOnce() throws Exception {
        Vertx vertx = Vertx.vertx();
        try (var browser = HttpClient.newHttpClient()) {
            Router router = Router.router(vertx);
            var service = mock(AdminAuthService.class);
            when(service.loginWithOidc()).thenReturn(Future.succeededFuture(
                    new AdminAuthModels.IssuedSession(null, "test", "test")));
            when(service.denyOidcLogin()).thenReturn(Future.failedFuture("denied"));
            new OidcRoutes(client).register(router, vertx, _ -> true, service,
                    (ctx, _) -> ctx.response().putHeader("X-Test-Session", "ok"));
            var server = vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1")
                    .toCompletionStage().toCompletableFuture().get();
            String base = "http://127.0.0.1:" + server.actualPort() + "/auth/oidc/";
            var startRequest = HttpRequest.newBuilder(URI.create(base + "start")).build();
            var older = browser.send(startRequest, HttpResponse.BodyHandlers.discarding());
            URI olderLocation = URI.create(older.headers().firstValue("Location").orElseThrow());
            var response = browser.send(startRequest, HttpResponse.BodyHandlers.discarding());
            URI location = URI.create(response.headers().firstValue("Location").orElseThrow());
            String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
            String flags = cookie.toLowerCase(java.util.Locale.ROOT);
            assertTrue(flags.contains("samesite=lax") && flags.contains("secure") && flags.contains("httponly"));
            nonce = param(location, "nonce");
            // Two tabs share the newest binding. The stale tab must leave it untouched.
            var stale = HttpRequest.newBuilder(URI.create(base + "callback?code=old&state=" + param(olderLocation, "state")))
                    .header("Cookie", cookie.split(";")[0]).build();
            assertTrue(assertError(browser, stale).headers().allValues("Set-Cookie").isEmpty());
            assertEquals(0, exchanges);
            var callback = HttpRequest.newBuilder(URI.create(base + "callback?code=ok&state=" + param(location, "state")))
                    .header("Cookie", cookie.split(";")[0]).build();
            var success = browser.send(callback, HttpResponse.BodyHandlers.discarding());
            assertTrue(success.headers().firstValue("Set-Cookie").orElseThrow()
                    .toLowerCase(java.util.Locale.ROOT).contains("max-age=0"));
            assertEquals("/", success.headers().firstValue("Location").orElseThrow());
            assertEquals("ok", success.headers().firstValue("X-Test-Session").orElseThrow());
            var replay = browser.send(callback, HttpResponse.BodyHandlers.discarding());
            assertTrue(replay.headers().allValues("Set-Cookie").isEmpty());
            assertEquals("/?oidc=error", replay.headers().firstValue("Location").orElseThrow());
            var denied = client.start();
            nonce = param(denied.location(), "nonce");
            change = b -> b.subject("not-the-owner");
            var wrongUser = HttpRequest.newBuilder(URI.create(base + "callback?code=bad&state="
                            + param(denied.location(), "state")))
                    .header("Cookie", "__Host-tf_oidc=" + denied.binding()).build();
            var rejection = browser.send(wrongUser, HttpResponse.BodyHandlers.discarding());
            assertEquals("/?oidc=error", rejection.headers().firstValue("Location").orElseThrow());
            assertTrue(rejection.headers().firstValue("X-Test-Session").isEmpty());
            verify(service).denyOidcLogin();
            verify(service).loginWithOidc();
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OIDC_BROWSER_TEST", matches = "1")
    void chromiumReturnsFromAnotherSiteWithOnlyTheTransactionCookie() throws Exception {
        Vertx vertx = Vertx.vertx();
        var pool = JDBCPool.pool(vertx,
                new JDBCConnectOptions().setJdbcUrl("jdbc:sqlite::memory:"), new PoolOptions().setMaxSize(1));
        try {
            var service = new AdminAuthService(vertx, pool);
            AdminAuthServiceTest.createSchema(pool)
                    .compose(_ -> service.initialize())
                    .compose(bootstrap -> service.bootstrap(bootstrap.oneTimeToken(), "owner",
                            "correct horse battery staple".toCharArray(), true))
                    .compose(session -> service.logout(session.principal()))
                    .toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);

            var discoveryRequests = new AtomicInteger();
            var env = new java.util.HashMap<>(ENV);
            env.put("OIDC_PROVIDER_NAME", " Pocket ID ");
            var provider = new OidcClient(OidcSettings.from(env, true), Clock.systemUTC(), request -> {
                if (request.uri().getPath().equals("/.well-known/openid-configuration")
                        && discoveryRequests.incrementAndGet() > 2) {
                    throw new java.io.IOException("Synthetic provider outage");
                }
                return send(request);
            });
            var http = new HttpVerticle(new OidcRoutes(provider), service) {};
            http.init(vertx, vertx.getOrCreateContext());
            Router api = http.initRouter();
            // The synthetic provider uses the nonce as its one-time authorization code.
            api.get("/auth/oidc/callback").order(-1).handler(ctx -> {
                nonce = ctx.queryParams().get("code");
                ctx.next();
            });
            Router router = Router.router(vertx);
            router.route("/api/*").subRouter(api);
            router.get("/").handler(ctx -> ctx.end("Test frontend"));

            var server = vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var process = new ProcessBuilder("node", "scripts/oidc-browser.mjs",
                    Integer.toString(server.actualPort())).directory(new java.io.File("../web"))
                    .inheritIO().start();
            try {
                assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Chromium integration test timed out");
                assertEquals(0, process.exitValue(), "Chromium integration test failed");
                assertEquals(3, discoveryRequests.get());
                assertEquals(1, exchanges);
            } finally {
                process.destroyForcibly();
            }
        } finally {
            pool.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
