package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import telegram.files.repository.FileRepository;
import telegram.files.repository.TelegramRecord;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TelegramVerticleTest {

    @AfterEach
    void resetFactory() {
        TelegramVerticles.resetTelegramGatewayFactory();
    }

    @Test
    void usesConfiguredGatewayAndForwardsAuthorizationUpdates() {
        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(_ -> new TdApi.Ok());
        TelegramVerticles.configureTelegramGatewayFactory(() -> gateway);

        TelegramVerticle verticle = TelegramVerticles.create("/tmp/account-fixture");
        verticle.initializeTelegramGateway();
        gateway.emit(new TdApi.UpdateAuthorizationState(new TdApi.AuthorizationStateClosing()));

        assertSame(gateway, verticle.tdlibClient());
        assertInstanceOf(TdApi.AuthorizationStateClosing.class, verticle.lastAuthorizationState);
        assertTrue(gateway.requests().isEmpty());
    }

    @Test
    void scriptedGatewayCanModelTdlibErrorsWithoutNativeTelegram() {
        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(
                _ -> new TdApi.Error(404, "fixture not found")
        );
        gateway.initialize(_ -> { }, _ -> { }, _ -> { });

        assertTrue(gateway.execute(new TdApi.GetMe()).failed());
        assertNull(gateway.execute(new TdApi.GetMe(), true).result());
        assertEquals(2, gateway.requests().size());
    }

    @Test
    void accountListingDoesNotQueryTdlibWhileAccountIsStarting() {
        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(_ -> {
            throw new AssertionError("account listing must not query TDLib while waking");
        });
        TelegramVerticle verticle = new TelegramVerticle(
                new TelegramRecord(42L, "test", "/tmp/account-fixture", null),
                () -> gateway
        );
        verticle.initializeTelegramGateway();
        verticle.authorized = true;

        var account = verticle.getTelegramAccount().result();

        assertEquals("42", account.getString("id"));
        assertTrue(account.getBoolean("sleeping"));
        assertTrue(gateway.requests().isEmpty());
    }

    @Test
    void repeatedCompletedFileUpdatesAreRateLimited() throws Exception {
        Vertx vertx = Vertx.vertx();
        FileRepository fileRepository = DataVerticle.fileRepository;
        try {
            DataVerticle.fileRepository = mock(FileRepository.class);
            when(DataVerticle.fileRepository.getByUniqueId(any())).thenReturn(Future.succeededFuture());
            ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(_ -> new TdApi.Ok());
            TelegramVerticle verticle = new TelegramVerticle(
                    new TelegramRecord(42L, "test", "/tmp/account-fixture", null),
                    () -> gateway
            );
            verticle.init(vertx, vertx.getOrCreateContext());
            verticle.initializeTelegramGateway();
            AtomicInteger fileEvents = new AtomicInteger();
            CountDownLatch endMarker = new CountDownLatch(1);
            vertx.eventBus().<JsonObject>consumer(EventEnum.TELEGRAM_EVENT.address(), message -> {
                int type = message.body().getJsonObject("payload").getInteger("type");
                if (type == EventPayload.TYPE_FILE) fileEvents.incrementAndGet();
                if (type == EventPayload.TYPE_CONNECTION) endMarker.countDown();
            });

            for (int i = 0; i < 100; i++) {
                gateway.emit(completedFileUpdate(i));
            }
            gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateReady()));

            assertTrue(endMarker.await(10, TimeUnit.SECONDS));
            assertTrue(fileEvents.get() < 10, () -> "File events: " + fileEvents.get());
        } finally {
            DataVerticle.fileRepository = fileRepository;
            vertx.close();
        }
    }

    private static TdApi.UpdateFile completedFileUpdate(int id) {
        TdApi.File file = new TdApi.File();
        file.id = id;
        file.local = new TdApi.LocalFile();
        file.local.path = "/tmp/file-" + id;
        file.local.isDownloadingCompleted = true;
        file.remote = new TdApi.RemoteFile();
        file.remote.uniqueId = "file-" + id;
        return new TdApi.UpdateFile(file) {
            @Override
            public String toString() {
                return file.remote.uniqueId;
            }
        };
    }
}
