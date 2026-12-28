package telegram.files;

import io.vertx.core.Vertx;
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
import telegram.files.repository.TelegramRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(VertxExtension.class)
public class RepostedFileTest {

    private static final String UNIQUE_ID = "file";

    private static final long OLD_TELEGRAM_ID = 7;

    private static final long OLD_CHAT_ID = 100;

    private static final long OLD_CHANNEL_ID = 101;

    private static final long TELEGRAM_ID = 42;

    private static final long CHAT_ID = 200;

    private static final long MESSAGE_ID = 8;

    @TempDir
    private Path sourceDirectory;

    @TempDir
    private Path destinationDirectory;

    private TdApi.File file;

    private final ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(this::respond);

    private TelegramVerticle telegram;

    @BeforeEach
    void setUp(Vertx vertx, VertxTestContext testContext) throws Exception {
        file = file(Files.writeString(sourceDirectory.resolve("file.txt"), "content"));
        telegram = new TelegramVerticle(new TelegramRecord(TELEGRAM_ID, "test", "/tmp/account-42", null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.initializeTelegramGateway();
        telegram.client = gateway;
        AutomationsHolder.INSTANCE.autoRecords().add(transferAutomation(TELEGRAM_ID, CHAT_ID));
        vertx.deployVerticle(new DataVerticle())
                .compose(_ -> vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS))
                .onComplete(testContext.succeedingThenComplete());
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        AutomationsHolder.INSTANCE.autoRecords().remove(TELEGRAM_ID, CHAT_ID);
        AutomationsHolder.INSTANCE.autoRecords().remove(OLD_TELEGRAM_ID, OLD_CHANNEL_ID);
        DataVerticleTest.clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("A file known from another chat is transferred by the chat it is downloaded from")
    void downloadedRepostIsTransferred() throws Exception {
        createOldRecord(FileRecord.DownloadStatus.idle, FileRecord.TransferStatus.idle, null);

        MessyUtils.await(telegram.startDownload(CHAT_ID, MESSAGE_ID, file.id));
        file.local.isDownloadingCompleted = true;
        gateway.emit(updateFile(file));

        assertTrue(eventually(this::isTransferred));
        assertTrue(Files.exists(destinationDirectory.resolve("file.txt")));
        FileRecord fileRecord = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId(UNIQUE_ID));
        assertEquals(TELEGRAM_ID, fileRecord.telegramId());
        assertEquals(CHAT_ID, fileRecord.chatId());
        assertEquals(MESSAGE_ID, fileRecord.messageId());
        assertEquals("new caption", fileRecord.caption());
        assertEquals(0, fileRecord.threadChatId());
        assertEquals(0, fileRecord.messageThreadId());
    }

    @Test
    @DisplayName("A repost of a file that is already downloaded is transferred")
    void repostOfDownloadedFileIsTransferred() throws Exception {
        file.local.isDownloadingCompleted = true;
        createOldRecord(FileRecord.DownloadStatus.completed, FileRecord.TransferStatus.idle, file.local.path);

        MessyUtils.await(telegram.startDownload(CHAT_ID, MESSAGE_ID, file.id));

        assertTrue(eventually(this::isTransferred));
        assertTrue(Files.exists(destinationDirectory.resolve("file.txt")));
    }

    @Test
    @DisplayName("A repost of a file that is already transferred does not change its record")
    void repostOfTransferredFileKeepsItsRecord() {
        file.local.isDownloadingCompleted = true;
        createOldRecord(FileRecord.DownloadStatus.completed, FileRecord.TransferStatus.completed, "/archive/file.txt");

        MessyUtils.await(telegram.startDownload(CHAT_ID, MESSAGE_ID, file.id));

        FileRecord fileRecord = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId(UNIQUE_ID));
        assertEquals(OLD_CHAT_ID, fileRecord.chatId());
        assertEquals("/archive/file.txt", fileRecord.localPath());
    }

    @Test
    @DisplayName("A comment file that its channel transfers keeps its record when it is downloaded from another chat")
    void fileWithTransferKeepsItsRecord() {
        AutomationsHolder.INSTANCE.autoRecords().add(transferAutomation(OLD_TELEGRAM_ID, OLD_CHANNEL_ID));
        createRecord("post", OLD_CHANNEL_ID, FileRecord.DownloadStatus.completed, FileRecord.TransferStatus.completed, "/archive/post.txt");
        createOldRecord(FileRecord.DownloadStatus.idle, FileRecord.TransferStatus.idle, null);

        MessyUtils.await(telegram.startDownload(CHAT_ID, MESSAGE_ID, file.id));

        FileRecord fileRecord = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId(UNIQUE_ID));
        assertEquals(OLD_CHAT_ID, fileRecord.chatId());
        assertEquals("old caption", fileRecord.caption());
        assertEquals(file.id, fileRecord.id());
    }

    private TdApi.Object respond(TdApi.Function<?> request) {
        return switch (request) {
            case TdApi.GetFile _ -> file;
            case TdApi.GetMessage _ -> message(file);
            case TdApi.GetMessageThread _ -> new TdApi.Error(400, "Message has no thread");
            default -> new TdApi.Ok();
        };
    }

    private static void createOldRecord(FileRecord.DownloadStatus downloadStatus,
                                        FileRecord.TransferStatus transferStatus,
                                        String localPath) {
        createRecord(UNIQUE_ID, OLD_CHAT_ID, downloadStatus, transferStatus, localPath);
    }

    private static void createRecord(String uniqueId,
                                     long chatId,
                                     FileRecord.DownloadStatus downloadStatus,
                                     FileRecord.TransferStatus transferStatus,
                                     String localPath) {
        MessyUtils.await(DataVerticle.fileRepository.create(new FileRecord(
                3, uniqueId, OLD_TELEGRAM_ID, chatId, 5, 0, 1, false, 7, 0, "file", "text/plain", "file.txt",
                null, null, "old caption", null, localPath, downloadStatus.name(), transferStatus.name(),
                0, null, null, OLD_CHAT_ID, 9, 0
        )));
    }

    private static TdApi.File file(Path path) {
        TdApi.LocalFile local = new TdApi.LocalFile();
        local.path = path.toString();
        local.canBeDownloaded = true;
        TdApi.RemoteFile remote = new TdApi.RemoteFile();
        remote.uniqueId = UNIQUE_ID;
        return new TdApi.File(30, 7, 7, local, remote);
    }

    private static TdApi.Message message(TdApi.File file) {
        TdApi.MessageDocument content = new TdApi.MessageDocument();
        content.document = new TdApi.Document("file.txt", "text/plain", null, null, file);
        content.caption = new TdApi.FormattedText("new caption", null);
        TdApi.Message message = new TdApi.Message();
        message.id = MESSAGE_ID;
        message.chatId = CHAT_ID;
        message.date = 2;
        message.content = content;
        return message;
    }

    private static TdApi.UpdateFile updateFile(TdApi.File file) {
        return new TdApi.UpdateFile(file) {
            @Override
            public String toString() {
                return file.remote.uniqueId;
            }
        };
    }

    private boolean isTransferred() {
        return MessyUtils.await(DataVerticle.fileRepository.getByUniqueId(UNIQUE_ID))
                .isTransferStatus(FileRecord.TransferStatus.completed);
    }

    private static boolean eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private SettingAutoRecords.Automation transferAutomation(long telegramId, long chatId) {
        SettingAutoRecords.TransferRule rule = new SettingAutoRecords.TransferRule();
        rule.destination = destinationDirectory.toString();
        rule.transferPolicy = Transfer.TransferPolicy.DIRECT;
        rule.duplicationPolicy = Transfer.DuplicationPolicy.OVERWRITE;
        SettingAutoRecords.Automation automation = new SettingAutoRecords.Automation();
        automation.telegramId = telegramId;
        automation.chatId = chatId;
        automation.transfer = new SettingAutoRecords.TransferConfig();
        automation.transfer.enabled = true;
        automation.transfer.rule = rule;
        return automation;
    }
}
