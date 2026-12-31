package telegram.files;

import io.vertx.core.DeploymentOptions;
import io.vertx.core.Vertx;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonObject;
import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import telegram.files.repository.SettingAutoRecords;
import telegram.files.repository.SettingKey;
import telegram.files.repository.TelegramRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static telegram.files.AutomationQueueTest.CHAT_ID;
import static telegram.files.AutomationQueueTest.TELEGRAM_ID;
import static telegram.files.AutomationQueueTest.eventually;

public class ApplicationRestartTest {

    private static final List<String> FILES = List.of("first", "second", "third");

    @TempDir
    private Path sourceDirectory;

    @TempDir
    private Path destinationDirectory;

    private ScriptedTelegramGateway gateway;

    private Vertx vertx;

    private ApplicationLifecycle lifecycle;

    private boolean closeFails;

    @BeforeEach
    void setUp() throws Exception {
        TelegramVerticles.configureTelegramGatewayFactory(() -> gateway = new ScriptedTelegramGateway(this::respond));
        Path accountDirectory = Files.createDirectories(Path.of(Config.TELEGRAM_ROOT, "account-42").toAbsolutePath());
        SettingAutoRecords automations = new SettingAutoRecords();
        automations.add(AutomationQueueTest.automation(destinationDirectory));

        Vertx setup = Vertx.vertx();
        MessyUtils.await(setup.deployVerticle(new DataVerticle()));
        MessyUtils.await(DataVerticle.telegramRepository.create(new TelegramRecord(TELEGRAM_ID, "test", accountDirectory.toString(), null)));
        saveSetting(SettingKey.automation, Json.encode(automations));
        saveSetting(SettingKey.autoDownloadLimit, "0");
        for (String file : FILES) {
            AutomationQueueTest.createDownloadedFile(FILES.indexOf(file) + 1, sourceDirectory.resolve(file));
        }
        MessyUtils.await(setup.close());
    }

    @AfterEach
    void tearDown() throws Exception {
        stopApplication();
        TelegramVerticles.resetTelegramGatewayFactory();
        MessyUtils.await(DataVerticleTest.clear(vertx));
    }

    @ParameterizedTest(name = "account closes with an error: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("Waiting downloads and transfers continue after the application restarts")
    void waitingDownloadsAndTransfersContinueAfterRestart(boolean closeFails) throws Exception {
        this.closeFails = closeFails;
        startApplication();
        authorize();
        vertx.eventBus().publish(EventEnum.MESSAGE_RECEIVED.address(),
                JsonObject.of("telegramId", TELEGRAM_ID, "chatId", CHAT_ID, "messageId", 101));
        FILES.forEach(file -> AutomationQueueTest.publishCompleted(vertx, file));
        assertTrue(eventually(() -> requested(TdApi.GetMessage.class) && FILES.stream().anyMatch(AutomationQueueTest::isTransferred)));
        saveSetting(SettingKey.autoDownloadLimit, "5");
        assertFalse(FILES.stream().allMatch(AutomationQueueTest::isTransferred));
        assertFalse(requested(TdApi.AddFileToDownloads.class));

        stopApplication();
        startApplication();
        assertFalse(requested(TdApi.GetMessage.class));
        authorize();

        assertTrue(eventually(() -> requested(TdApi.AddFileToDownloads.class)));
        assertTrue(eventually(() -> FILES.stream().allMatch(AutomationQueueTest::isTransferred)));
    }

    private void startApplication() {
        vertx = Vertx.vertx();
        lifecycle = new ApplicationLifecycle(Duration.ofSeconds(30), _ -> { }, Runnable::run);
        lifecycle.attach(vertx);
        MessyUtils.await(Start.deployVerticles(vertx, lifecycle, new DeploymentOptions().setConfig(JsonObject.of("http.port", 0))));
    }

    private void stopApplication() throws Exception {
        lifecycle.shutdown();
        TelegramVerticles.getAll().clear();
        AutomationQueueTest.clearMemory();
    }

    private void authorize() {
        gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateReady()));
        gateway.emit(new TdApi.UpdateAuthorizationState(new TdApi.AuthorizationStateReady()));
    }

    private boolean requested(Class<? extends TdApi.Function<?>> method) {
        return gateway.requests().stream().anyMatch(method::isInstance);
    }

    private static void saveSetting(SettingKey key, String value) {
        MessyUtils.await(DataVerticle.settingRepository.createOrUpdate(key.name(), value));
    }

    private TdApi.Object respond(TdApi.Function<?> request) {
        return switch (request) {
            case TdApi.Close _ when closeFails -> new TdApi.Error(500, "Request aborted");
            case TdApi.Close _ -> {
                gateway.emit(new TdApi.UpdateAuthorizationState(new TdApi.AuthorizationStateClosed()));
                yield new TdApi.Ok();
            }
            case TdApi.GetFile getFile -> AutomationQueueTest.file(getFile.fileId);
            case TdApi.GetMessage getMessage -> AutomationQueueTest.message((int) getMessage.messageId);
            case TdApi.GetMessageThread _ -> new TdApi.Error(400, "Message has no thread");
            default -> new TdApi.Ok();
        };
    }
}
