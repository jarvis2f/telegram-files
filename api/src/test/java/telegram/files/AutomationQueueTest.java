package telegram.files;

import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import telegram.files.repository.FileRecord;
import telegram.files.repository.SettingAutoRecords;
import telegram.files.repository.SettingAutomationQueue;
import telegram.files.repository.SettingKey;
import telegram.files.repository.TelegramRecord;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(VertxExtension.class)
public class AutomationQueueTest {

    static final long TELEGRAM_ID = 42;

    static final long CHAT_ID = 100;

    @TempDir
    private Path sourceDirectory;

    @TempDir
    private Path destinationDirectory;

    private final ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(this::respond);

    private TelegramVerticle telegram;

    private volatile TdApi.Error messageError;

    @BeforeEach
    void setUp(Vertx vertx, VertxTestContext testContext) {
        telegram = new TelegramVerticle(new TelegramRecord(TELEGRAM_ID, "test", "/tmp/account-42", null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.client = gateway;
        telegram.authorized = true;
        TelegramVerticles.add(telegram);
        AutomationsHolder.INSTANCE.autoRecords().add(automation(destinationDirectory));
        vertx.deployVerticle(new DataVerticle()).onComplete(testContext.succeedingThenComplete());
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) throws Exception {
        TelegramVerticles.remove(telegram);
        clearMemory();
        DataVerticleTest.clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("Waiting downloads are started after a restart")
    void waitingDownloadsAreStartedAfterRestart(Vertx vertx) throws Exception {
        saveWaitingDownload(vertx);
        assertFalse(isDownloadStarted(101));

        MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));

        assertTrue(eventually(() -> isDownloadStarted(101)));
    }

    @Test
    @DisplayName("A waiting download is started after a failed lookup")
    void waitingDownloadIsStartedAfterAFailedLookup(Vertx vertx) throws Exception {
        saveWaitingDownload(vertx);
        messageError = new TdApi.Error(500, "Request aborted");
        MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        assertTrue(eventually(() -> messageLookups() == 2));
        assertFalse(isDownloadStarted(101));

        messageError = null;

        assertTrue(eventually(() -> isDownloadStarted(101)));
    }

    @Test
    @DisplayName("A waiting download whose lookup is pending is looked up once and saved again")
    void waitingDownloadWithPendingLookupIsSavedAgain(Vertx vertx) throws Exception {
        saveWaitingDownload(vertx);
        gateway.delayNext(TdApi.GetMessage.class);
        String deploymentId = MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        assertTrue(eventually(() -> messageLookups() == 2));
        Thread.sleep(11_000);
        assertEquals(2, messageLookups());

        restart(vertx, deploymentId);
        MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));

        assertTrue(eventually(() -> isDownloadStarted(101)));
    }

    @Test
    @DisplayName("A waiting download whose message was deleted is not saved again")
    void waitingDownloadOfDeletedMessageIsNotSavedAgain(Vertx vertx) throws Exception {
        saveWaitingDownload(vertx);
        messageError = new TdApi.Error(404, "Not Found");
        String deploymentId = MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        assertTrue(eventually(() -> messageLookups() == 2));
        Thread.sleep(500);

        restart(vertx, deploymentId);

        assertEquals(List.of(), AutomationsHolder.INSTANCE.queue().downloads());
    }

    @Test
    @DisplayName("Waiting transfers are started after a restart")
    void waitingTransfersAreStartedAfterRestart(Vertx vertx) throws Exception {
        List<String> files = List.of("first", "second", "third");
        for (String file : files) {
            createDownloadedFile(files.indexOf(file) + 1, sourceDirectory.resolve(file));
        }
        String deploymentId = MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        files.forEach(file -> publishCompleted(vertx, file));
        Thread.sleep(1500);

        restart(vertx, deploymentId);
        assertFalse(files.stream().allMatch(AutomationQueueTest::isTransferred));
        MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));

        assertTrue(eventually(() -> files.stream().allMatch(AutomationQueueTest::isTransferred)));
    }

    private void saveWaitingDownload(Vertx vertx) throws Exception {
        MessyUtils.await(DataVerticle.settingRepository.createOrUpdate(SettingKey.autoDownloadLimit.name(), "0"));
        String deploymentId = MessyUtils.await(vertx.deployVerticle(new AutoDownloadVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        vertx.eventBus().publish(EventEnum.MESSAGE_RECEIVED.address(),
                JsonObject.of("telegramId", TELEGRAM_ID, "chatId", CHAT_ID, "messageId", 101));
        assertTrue(eventually(() -> messageLookups() == 1));

        restart(vertx, deploymentId);
        MessyUtils.await(DataVerticle.settingRepository.createOrUpdate(SettingKey.autoDownloadLimit.name(), "5"));
    }

    private long messageLookups() {
        return gateway.requests().stream().filter(TdApi.GetMessage.class::isInstance).count();
    }

    private static void restart(Vertx vertx, String deploymentId) throws Exception {
        MessyUtils.await(vertx.undeploy(deploymentId));
        clearMemory();
        MessyUtils.await(AutomationsHolder.INSTANCE.init());
        assertEquals(SettingAutomationQueue.EMPTY,
                MessyUtils.await(DataVerticle.settingRepository.getByKey(SettingKey.automationQueue)));
    }

    static void clearMemory() throws Exception {
        AutomationsHolder.INSTANCE.autoRecords().remove(TELEGRAM_ID, CHAT_ID);
        setField("initialized", false);
        setField("queue", SettingAutomationQueue.EMPTY);
    }

    private static void setField(String name, Object value) throws Exception {
        Field field = AutomationsHolder.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(AutomationsHolder.INSTANCE, value);
    }

    private TdApi.Object respond(TdApi.Function<?> request) {
        return switch (request) {
            case TdApi.GetFile getFile -> file(getFile.fileId);
            case TdApi.GetMessage _ when messageError != null -> messageError;
            case TdApi.GetMessage getMessage -> message((int) getMessage.messageId);
            case TdApi.GetMessageThread _ -> new TdApi.Error(400, "Message has no thread");
            default -> new TdApi.Ok();
        };
    }

    static SettingAutoRecords.Automation automation(Path destinationDirectory) {
        SettingAutoRecords.Automation automation = new SettingAutoRecords.Automation();
        automation.telegramId = TELEGRAM_ID;
        automation.chatId = CHAT_ID;
        automation.preload = new SettingAutoRecords.PreloadConfig();
        automation.download = new SettingAutoRecords.DownloadConfig();
        automation.download.enabled = true;
        automation.download.rule = new SettingAutoRecords.DownloadRule();
        automation.transfer = new SettingAutoRecords.TransferConfig();
        automation.transfer.enabled = true;
        automation.transfer.rule = new SettingAutoRecords.TransferRule();
        automation.transfer.rule.destination = destinationDirectory.toString();
        automation.transfer.rule.transferPolicy = Transfer.TransferPolicy.DIRECT;
        automation.transfer.rule.duplicationPolicy = Transfer.DuplicationPolicy.OVERWRITE;
        return automation;
    }

    static void createDownloadedFile(int id, Path file) throws IOException {
        String uniqueId = Files.writeString(file, "content").getFileName().toString();
        MessyUtils.await(DataVerticle.fileRepository.create(new FileRecord(
                id, uniqueId, TELEGRAM_ID, CHAT_ID, id, 0, 1, false, 1, 0, "file", null, uniqueId, null, null, null, null,
                file.toString(), FileRecord.DownloadStatus.completed.name(), FileRecord.TransferStatus.idle.name(),
                0, null, null, 0, 0, 0
        )));
    }

    static void publishCompleted(Vertx vertx, String uniqueId) {
        EventPayload payload = EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                .put("uniqueId", uniqueId)
                .put("downloadStatus", FileRecord.DownloadStatus.completed.name()));
        vertx.eventBus().publish(EventEnum.TELEGRAM_EVENT.address(),
                JsonObject.of("telegramId", TELEGRAM_ID, "payload", JsonObject.mapFrom(payload)));
    }

    static boolean isTransferred(String uniqueId) {
        return MessyUtils.await(DataVerticle.fileRepository.getByUniqueId(uniqueId))
                .isTransferStatus(FileRecord.TransferStatus.completed);
    }

    private boolean isDownloadStarted(int id) {
        return gateway.requests().stream()
                .anyMatch(request -> request instanceof TdApi.AddFileToDownloads add && add.fileId == id);
    }

    static TdApi.File file(int id) {
        TdApi.LocalFile local = new TdApi.LocalFile();
        local.path = "";
        local.canBeDownloaded = true;
        TdApi.RemoteFile remote = new TdApi.RemoteFile();
        remote.uniqueId = "file-" + id;
        return new TdApi.File(id, 1, 1, local, remote);
    }

    static TdApi.Message message(int id) {
        TdApi.MessageDocument content = new TdApi.MessageDocument();
        content.document = new TdApi.Document("file.txt", "text/plain", null, null, file(id));
        content.caption = new TdApi.FormattedText("", null);
        TdApi.Message message = new TdApi.Message();
        message.id = id;
        message.chatId = CHAT_ID;
        message.content = content;
        return message;
    }

    static boolean eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }
}
