package telegram.files.security.auth;

import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class OidcConcurrencyTest {
    @Test void stalledDiscoveryIsBoundedAndLeavesTheSharedWorkerFree() throws Exception {
        var vertx = Vertx.vertx(new VertxOptions().setWorkerPoolSize(1));
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(OidcRoutes.PROVIDER_CONCURRENCY);
        var calls = new AtomicInteger();
        var settings = OidcSettings.from(Map.of("OIDC_ENABLED", "true", "OIDC_ISSUER", "https://id.example.org",
                "OIDC_REDIRECT_URI", "https://files.example.org/api/auth/oidc/callback", "OIDC_CLIENT_ID", "files",
                "OIDC_CLIENT_SECRET", "fixture", "OIDC_ADMIN_SUBJECT", "owner"), true);
        var provider = new OidcClient(settings, Clock.systemUTC(), _ -> {
            calls.incrementAndGet();
            started.countDown();
            release.await(15, TimeUnit.SECONDS);
            throw new IOException("provider offline");
        });
        try (var browser = HttpClient.newHttpClient()) {
            Router router = Router.router(vertx);
            new OidcRoutes(provider).register(router, vertx, _ -> true, mock(AdminAuthService.class),
                    (_, _) -> fail("No session should be issued"));
            var server = vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.actualPort() + "/auth/oidc/start"))
                    .timeout(Duration.ofSeconds(20)).build();
            var requests = new ArrayList<CompletableFuture<HttpResponse<Void>>>();
            try {
                for (int i = 0; i < OidcRoutes.PROVIDER_CONCURRENCY; i++) {
                    requests.add(browser.sendAsync(request, HttpResponse.BodyHandlers.discarding()));
                }
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var rejected = browser.sendAsync(request, HttpResponse.BodyHandlers.discarding()).get(5, TimeUnit.SECONDS);
                assertEquals(303, rejected.statusCode());
                assertEquals("/?oidc=error", rejected.headers().firstValue("Location").orElseThrow());
                assertTrue(rejected.headers().allValues("Set-Cookie").isEmpty());
                assertEquals(OidcRoutes.PROVIDER_CONCURRENCY, calls.get());
                assertTrue(vertx.executeBlocking(() -> true).toCompletionStage().toCompletableFuture()
                        .get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            for (var pending : requests) assertEquals(303, pending.get(5, TimeUnit.SECONDS).statusCode());
            browser.send(request, HttpResponse.BodyHandlers.discarding());
            assertEquals(OidcRoutes.PROVIDER_CONCURRENCY + 1, calls.get());
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
