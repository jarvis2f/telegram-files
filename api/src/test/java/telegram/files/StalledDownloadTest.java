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
import telegram.files.repository.FileRecord;
import telegram.files.repository.TelegramRecord;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(VertxExtension.class)
public class StalledDownloadTest {

    private static final long TELEGRAM_ID = 42;

    private static final long CHAT_ID = 1;

    private static final int FIVE_MINUTES = 10;

    private final Map<Integer, TdApi.File> files = new HashMap<>();

    private final Set<Long> deletedMessages = new HashSet<>();

    private final ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(this::respond);

    private TelegramVerticle telegram;

    @BeforeEach
    void setUp(Vertx vertx, VertxTestContext testContext) {
        telegram = new TelegramVerticle(new TelegramRecord(TELEGRAM_ID, "test", "/tmp/account-42", null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.initializeTelegramGateway();
        telegram.client = gateway;
        telegram.authorized = true;
        gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateReady()));
        vertx.deployVerticle(new DataVerticle()).onComplete(testContext.succeedingThenComplete());
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        DataVerticleTest.clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("A stalled download is restarted three times, then released")
    void stalledDownloadIsRestartedThenReleased() {
        createDownload(101);

        reconcile(FIVE_MINUTES);
        assertEquals(0, restarts(101));

        reconcile(1);
        assertEquals(1, restarts(101));
        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));

        reconcile(2 * FIVE_MINUTES);
        assertEquals(3, restarts(101));
        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));

        reconcile(FIVE_MINUTES);
        assertEquals(3, restarts(101));
        assertEquals(FileRecord.DownloadStatus.idle, downloadStatus(101));
        assertTrue(isRemovedFromDownloads(101));
    }

    @Test
    @DisplayName("Downloads waiting for bandwidth are restarted one at a time and never released")
    void waitingDownloadsAreRestartedInTurn() {
        List<Integer> waiting = List.of(101, 102, 103);
        waiting.forEach(this::createDownload);

        reconcile(FIVE_MINUTES);
        for (int pass = 1; pass <= 60; pass++) {
            long restartsBefore = waiting.stream().mapToLong(this::restarts).sum();
            Map<Integer, Long> restartsByFile = new HashMap<>();
            waiting.forEach(id -> restartsByFile.put(id, restarts(id)));
            reconcile(1);
            long restartsAfter = waiting.stream().mapToLong(this::restarts).sum();
            assertTrue(restartsAfter - restartsBefore <= 1);
            waiting.stream()
                    .filter(id -> restarts(id) > restartsByFile.get(id))
                    .forEach(id -> files.get(id).local.downloadedSize += 100);
        }

        waiting.forEach(id -> {
            assertTrue(restarts(id) > 1);
            assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(id));
        });
    }

    @Test
    @DisplayName("Time without a connection does not count as stalled")
    void timeWithoutConnectionIsNotStalled() {
        createDownload(101);
        gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateConnecting()));

        reconcile(5 * FIVE_MINUTES);

        assertEquals(0, restarts(101));
        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));
    }

    @Test
    @DisplayName("A stalled download whose message was deleted fails and can be retried")
    void stalledDownloadOfDeletedMessageFails() {
        createDownload(101);
        deletedMessages.add(101L);

        reconcile(FIVE_MINUTES + 1);
        assertEquals(FileRecord.DownloadStatus.error, downloadStatus(101));
        assertEquals(0, restarts(101));
        assertTrue(isRemovedFromDownloads(101));

        files.get(101).local.isDownloadingActive = false;
        gateway.emit(updateFile(files.get(101)));
        reconcile(1);
        assertEquals(FileRecord.DownloadStatus.error, downloadStatus(101));

        deletedMessages.clear();
        MessyUtils.await(telegram.startDownload(CHAT_ID, 101L, 101));
        assertEquals(1, restarts(101));
    }

    @Test
    @DisplayName("Cancelled and removed downloads leave the TDLib download list")
    void cancelledAndRemovedDownloadsLeaveTheDownloadList() {
        createDownload(101);
        createDownload(102);
        createDownload(103);
        createDownload(104);

        MessyUtils.await(telegram.cancelDownload(101));
        MessyUtils.await(telegram.removeFile(102, "file-102"));
        MessyUtils.await(telegram.removeFile(103, "file-104"));

        assertTrue(isRemovedFromDownloads(101));
        assertTrue(isRemovedFromDownloads(102));
        assertFalse(isRemovedFromDownloads(103));
    }

    private TdApi.Object respond(TdApi.Function<?> request) {
        return switch (request) {
            case TdApi.GetFile getFile -> files.get(getFile.fileId);
            case TdApi.GetMessage getMessage when deletedMessages.contains(getMessage.messageId) ->
                    new TdApi.Error(404, "Not Found");
            case TdApi.GetMessage getMessage -> message(files.get((int) getMessage.messageId));
            case TdApi.GetMessageThread _ -> new TdApi.Error(400, "Message has no thread");
            default -> new TdApi.Ok();
        };
    }

    private void createDownload(int id) {
        TdApi.LocalFile local = new TdApi.LocalFile();
        local.path = "";
        local.canBeDownloaded = true;
        local.isDownloadingActive = true;
        TdApi.RemoteFile remote = new TdApi.RemoteFile();
        remote.uniqueId = "file-" + id;
        files.put(id, new TdApi.File(id, 1000, 1000, local, remote));
        MessyUtils.await(DataVerticle.fileRepository.create(new FileRecord(
                id, remote.uniqueId, TELEGRAM_ID, CHAT_ID, id, 0, 1, false, 1000, 0, "file", null, "file.txt",
                null, null, null, null, null, FileRecord.DownloadStatus.downloading.name(),
                FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
        )));
    }

    private static TdApi.Message message(TdApi.File file) {
        TdApi.MessageDocument content = new TdApi.MessageDocument();
        content.document = new TdApi.Document("file.txt", "text/plain", null, null, file);
        content.caption = new TdApi.FormattedText("", null);
        TdApi.Message message = new TdApi.Message();
        message.id = file.id;
        message.chatId = CHAT_ID;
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

    private void reconcile(int passes) {
        for (int i = 0; i < passes; i++) {
            MessyUtils.await(telegram.reconcileDownloadStatuses());
        }
    }

    private FileRecord.DownloadStatus downloadStatus(int id) {
        FileRecord fileRecord = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId("file-" + id));
        return FileRecord.DownloadStatus.valueOf(fileRecord.downloadStatus());
    }

    private long restarts(int id) {
        return gateway.requests().stream()
                .filter(request -> request instanceof TdApi.AddFileToDownloads add && add.fileId == id)
                .count();
    }

    private boolean isRemovedFromDownloads(int id) {
        return gateway.requests().stream()
                .anyMatch(request -> request instanceof TdApi.RemoveFileFromDownloads remove && remove.fileId == id);
    }
}
