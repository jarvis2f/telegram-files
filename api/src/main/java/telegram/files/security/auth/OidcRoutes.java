package telegram.files.security.auth;

import io.vertx.core.Vertx;
import io.vertx.core.http.Cookie;
import io.vertx.core.http.CookieSameSite;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import telegram.files.Config;
import telegram.files.security.auth.AdminAuthModels.IssuedSession;

import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class OidcRoutes {
    private static final String COOKIE = "__Host-tf_oidc";
    private final OidcClient client;

    public OidcRoutes() {
        var settings = OidcSettings.from(System.getenv(), Config.HTTP_SECURE_COOKIES);
        client = settings == null ? null : new OidcClient(settings);
    }

    OidcRoutes(OidcClient client) { this.client = client; }

    public boolean enabled() { return client != null; }

    public void register(Router router, Vertx vertx, Predicate<RoutingContext> allow,
                         AdminAuthService service, BiConsumer<RoutingContext, IssuedSession> cookies) {
        if (!enabled()) return;
        router.get("/auth/oidc/start").handler(ctx -> {
            if (!allow.test(ctx)) return;
            if ("cross-site".equals(ctx.request().getHeader("Sec-Fetch-Site"))) {
                redirect(ctx, "/?oidc=error");
                return;
            }
            vertx.executeBlocking(client::start, false).onSuccess(start -> {
                ctx.response().addCookie(binding(start.binding(), OidcClient.TTL_SECONDS));
                redirect(ctx, start.location().toASCIIString());
            }).onFailure(_ -> redirect(ctx, "/?oidc=error"));
        });
        router.get("/auth/oidc/callback").handler(ctx -> {
            Cookie cookie = ctx.request().getCookie(COOKIE);
            ctx.response().addCookie(binding("", 0));
            var params = ctx.queryParams();
            if (cookie == null || params.getAll("state").size() != 1 || params.getAll("iss").size() > 1) {
                redirect(ctx, "/?oidc=error");
                return;
            }
            var attempt = client.consume(params.get("state"), cookie.getValue());
            if (attempt == null) {
                redirect(ctx, "/?oidc=error");
                return;
            }
            String issuer = params.get("iss");
            String code = !params.contains("error") && params.getAll("code").size() == 1 ? params.get("code") : null;
            vertx.executeBlocking(() -> client.verify(attempt, code, issuer), false)
                    .otherwise(false)
                    .compose(valid -> valid ? service.loginWithOidc() : service.denyOidcLogin())
                    .onSuccess(session -> {
                        cookies.accept(ctx, session);
                        redirect(ctx, "/");
                    })
                    .onFailure(_ -> redirect(ctx, "/?oidc=error"));
        });
    }

    private static Cookie binding(String value, int ttl) {
        return Cookie.cookie(COOKIE, value).setPath("/").setSecure(true).setHttpOnly(true)
                .setSameSite(CookieSameSite.LAX).setMaxAge(ttl);
    }

    private static void redirect(RoutingContext ctx, String location) {
        ctx.response().setStatusCode(303).putHeader("Cache-Control", "no-store")
                .putHeader("Referrer-Policy", "no-referrer").putHeader("Location", location).end();
    }
}
