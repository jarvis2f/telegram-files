package telegram.files.security.auth;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.http.Cookie;
import io.vertx.core.http.CookieSameSite;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import telegram.files.Config;
import telegram.files.security.auth.AdminAuthModels.IssuedSession;

import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class OidcRoutes {
    private static final String COOKIE = "__Host-tf_oidc";
    static final int PROVIDER_CONCURRENCY = 4;
    private final Semaphore slots = new Semaphore(PROVIDER_CONCURRENCY);
    private final OidcClient client;

    public OidcRoutes() {
        var settings = OidcSettings.from(System.getenv(), Config.HTTP_SECURE_COOKIES);
        client = settings == null ? null : new OidcClient(settings);
    }

    OidcRoutes(OidcClient client) { this.client = client; }

    private boolean enabled() { return client != null; }

    public JsonObject bootstrapStatus(boolean required) {
        boolean available = enabled() && !required;
        var status = JsonObject.of("required", required, "oidcEnabled", available);
        if (available && client.providerName() != null) status.put("oidcProviderName", client.providerName());
        return status;
    }

    public void register(Router router, Vertx vertx, Predicate<RoutingContext> allow,
                         AdminAuthService service, BiConsumer<RoutingContext, IssuedSession> cookies) {
        if (!enabled()) return;
        // The executor is scoped to the owning verticle. Never queue provider work on the default pool.
        var provider = vertx.createSharedWorkerExecutor("oidc-provider", PROVIDER_CONCURRENCY);
        router.get("/auth/oidc/start").handler(ctx -> {
            if (!allow.test(ctx)) return;
            if ("cross-site".equals(ctx.request().getHeader("Sec-Fetch-Site"))) {
                redirect(ctx, "/?oidc=error");
                return;
            }
            submit(provider, client::start).onSuccess(start -> {
                ctx.response().addCookie(binding(start.binding(), OidcClient.TTL_SECONDS));
                redirect(ctx, start.location().toASCIIString());
            }).onFailure(_ -> redirect(ctx, "/?oidc=error"));
        });
        router.get("/auth/oidc/callback").handler(ctx -> {
            Cookie cookie = ctx.request().getCookie(COOKIE);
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
            ctx.response().addCookie(binding("", 0));
            String issuer = params.get("iss");
            String code = !params.contains("error") && params.getAll("code").size() == 1 ? params.get("code") : null;
            submit(provider, () -> client.verify(attempt, code, issuer))
                    .otherwise(false)
                    .compose(valid -> valid ? service.loginWithOidc() : service.denyOidcLogin())
                    .onSuccess(session -> {
                        cookies.accept(ctx, session);
                        redirect(ctx, "/");
                    })
                    .onFailure(_ -> redirect(ctx, "/?oidc=error"));
        });
    }

    private <T> Future<T> submit(WorkerExecutor provider, Callable<T> operation) {
        if (!slots.tryAcquire()) return Future.failedFuture("OIDC provider busy");
        try {
            return provider.executeBlocking(operation, false).onComplete(_ -> slots.release());
        } catch (RuntimeException failure) {
            slots.release();
            return Future.failedFuture(failure);
        }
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
