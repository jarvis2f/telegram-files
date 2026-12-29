package telegram.files.security.auth;

import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.id.ClientID;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** One trusted issuer and exactly one allowed subject for the existing local administrator. */
record OidcSettings(URI issuer, ClientID client, Secret secret, URI callback, String subject,
                    String providerName) {
    private static final int MAX_PROVIDER_NAME_LENGTH = 64;

    static OidcSettings from(Map<String, String> env, boolean secureCookies) {
        String enabled = env.getOrDefault("OIDC_ENABLED", "false");
        if ("false".equalsIgnoreCase(enabled)) return null;
        if (!"true".equalsIgnoreCase(enabled) || !secureCookies) {
            throw new IllegalArgumentException("OIDC requires OIDC_ENABLED=true and HTTP_SECURE_COOKIES=true");
        }
        URI issuer = https(required(env, "OIDC_ISSUER"));
        URI callback = https(required(env, "OIDC_REDIRECT_URI"));
        if (!"/api/auth/oidc/callback".equals(callback.getRawPath())) {
            throw new IllegalArgumentException("OIDC_REDIRECT_URI must end with /api/auth/oidc/callback");
        }
        String secret = env.getOrDefault("OIDC_CLIENT_SECRET", "");
        String file = env.getOrDefault("OIDC_CLIENT_SECRET_FILE", "");
        if (secret.isBlank() == file.isBlank()) {
            throw new IllegalArgumentException("Set exactly one OIDC client secret or secret file");
        }
        if (!file.isBlank()) {
            try {
                secret = Files.readString(Path.of(file)).stripTrailing();
            } catch (IOException | RuntimeException error) {
                throw new IllegalArgumentException("Cannot read OIDC client secret file");
            }
        }
        if (secret.isBlank()) throw new IllegalArgumentException("Empty OIDC secret");
        return new OidcSettings(issuer, new ClientID(required(env, "OIDC_CLIENT_ID")), new Secret(secret),
                callback, required(env, "OIDC_ADMIN_SUBJECT"), providerName(env.getOrDefault("OIDC_PROVIDER_NAME", "")));
    }

    private static String providerName(String raw) {
        if (raw.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
            throw new IllegalArgumentException("Invalid control character in OIDC_PROVIDER_NAME");
        }
        String name = raw.strip();
        if (name.codePointCount(0, name.length()) > MAX_PROVIDER_NAME_LENGTH) {
            throw new IllegalArgumentException("OIDC_PROVIDER_NAME exceeds " + MAX_PROVIDER_NAME_LENGTH + " characters");
        }
        return name.isEmpty() ? null : name;
    }

    private static String required(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException("Missing or invalid " + key);
        }
        return value;
    }

    static URI https(String raw) {
        try {
            URI uri = URI.create(raw);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null && uri.normalize().equals(uri)) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // Do not echo a malformed URI into logs.
        }
        throw new IllegalArgumentException("Expected an absolute HTTPS URL without credentials, query or fragment");
    }

    @Override public String toString() { return "OidcSettings[redacted]"; }
}
