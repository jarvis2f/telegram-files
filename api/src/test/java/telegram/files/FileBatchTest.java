package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import telegram.files.repository.TelegramRecord;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith(VertxExtension.class)
public class FileBatchTest {

    private static final long TELEGRAM_ID = 42;

    private static final long UNKNOWN_TELEGRAM_ID = 43;

    private final TelegramVerticle telegram = new TelegramVerticle(
            new TelegramRecord(TELEGRAM_ID, "test", "/tmp/account-42", null),
            () -> new ScriptedTelegramGateway(_ -> null)
    );

    private HttpServer server;

    private HttpClient client;

    @BeforeEach
    void setUp(Vertx vertx) {
        TelegramVerticles.add(telegram);
        Router router = Router.router(vertx);
        router.post("/").handler(BodyHandler.create(false)).handler(ctx -> new HttpVerticle()
                .handleFileMultiple(ctx, (_, file) -> "deleted".equals(file.getString("uniqueId"))
                        ? Future.failedFuture("Message not found")
                        : Future.succeededFuture()));
        server = MessyUtils.await(vertx.createHttpServer().requestHandler(router).listen(0));
        client = vertx.createHttpClient();
    }

    @AfterEach
    void tearDown() {
        TelegramVerticles.remove(telegram);
        MessyUtils.await(client.close());
        MessyUtils.await(server.close());
    }

    @Test
    @DisplayName("A failed file does not hide the result of the others")
    void failedFileDoesNotHideTheOthers() {
        Response response = send(file(TELEGRAM_ID, "ok-1"), file(TELEGRAM_ID, "deleted"),
                file(UNKNOWN_TELEGRAM_ID, "unknown-account"), file(TELEGRAM_ID, "ok-2"));

        assertEquals(200, response.status());
        assertEquals(2, response.body().getInteger("succeeded"));
        assertEquals(new JsonArray(List.of(
                JsonObject.of("uniqueId", "deleted", "error", "Message not found"),
                JsonObject.of("uniqueId", "unknown-account", "error", "Telegram account not found!")
        )), response.body().getJsonArray("failed"));
    }

    @Test
    @DisplayName("The request fails when every file fails")
    void requestFailsWhenEveryFileFails() {
        Response response = send(file(TELEGRAM_ID, "deleted"));

        assertEquals(400, response.status());
        assertEquals("Message not found", response.body().getString("error"));
    }

    @Test
    @DisplayName("The request fails when the only file belongs to an unknown account")
    void requestFailsWhenTheAccountIsUnknown() {
        Response response = send(file(UNKNOWN_TELEGRAM_ID, "ok-1"));

        assertEquals(400, response.status());
        assertEquals("Telegram account not found!", response.body().getString("error"));
    }

    private Response send(JsonObject... files) {
        return MessyUtils.await(client.request(HttpMethod.POST, server.actualPort(), "localhost", "/")
                .compose(request -> request.send(JsonObject.of("files", new JsonArray(Arrays.asList(files))).toBuffer()))
                .compose(response -> response.body()
                        .map(body -> new Response(response.statusCode(), body.toJsonObject()))));
    }

    private static JsonObject file(long telegramId, String uniqueId) {
        return JsonObject.of("telegramId", telegramId, "uniqueId", uniqueId);
    }

    private record Response(int status, JsonObject body) {
    }
}
