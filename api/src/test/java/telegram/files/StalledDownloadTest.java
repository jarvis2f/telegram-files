package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import telegram.files.repository.FileRecord;
import telegram.files.repository.FileRepository;
import telegram.files.repository.TelegramRecord;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(VertxExtension.class)
public class StalledDownloadTest {

    private static final long TELEGRAM_ID = 42;

    private static final long CHAT_ID = 1;

    private static final int FIVE_MINUTES = 10;

    private final Map<Integer, TdApi.File> files = new HashMap<>();

    private final Set<Long> deletedMessages = new HashSet<>();

    private boolean removalFails = false;

    private volatile boolean statusUpdateRequested = false;

    private final ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(this::respond);

    private TelegramVerticle telegram;

    @BeforeEach
    void setUp(Vertx vertx, VertxTestContext testContext) {
        telegram = new TelegramVerticle(new TelegramRecord(TELEGRAM_ID, "test", "/tmp/account-42", null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.initializeTelegramGateway();
        telegram.client = gateway;
        telegram.authorized = true;
        connect();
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
        disconnect();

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

    @Test
    @DisplayName("A download paused during its recovery is not restarted")
    void downloadPausedDuringRecoveryIsNotRestarted() {
        createDownload(101);

        recoverAfter(() -> MessyUtils.await(telegram.togglePauseDownload(101, true)));

        assertEquals(0, restarts(101));
        assertFalse(files.get(101).local.isDownloadingActive);
    }

    @Test
    @DisplayName("A download cancelled during its recovery is not restarted")
    void downloadCancelledDuringRecoveryIsNotRestarted() {
        createDownload(101);

        recoverAfter(() -> MessyUtils.await(telegram.cancelDownload(101)));

        assertEquals(0, restarts(101));
        assertNull(MessyUtils.await(DataVerticle.fileRepository.getByUniqueId("file-101")));
    }

    @Test
    @DisplayName("A download completed during its recovery is not restarted")
    void downloadCompletedDuringRecoveryIsNotRestarted() {
        createDownload(101);

        recoverAfter(() -> complete(101));

        assertEquals(0, restarts(101));
        assertTrue(eventually(() -> downloadStatus(101) == FileRecord.DownloadStatus.completed));
    }

    @Test
    @DisplayName("A download cancelled and started again during its recovery is not restarted twice")
    void downloadStartedAgainDuringRecoveryIsNotRestartedTwice() {
        createDownload(101);

        recoverAfter(() -> {
            MessyUtils.await(telegram.cancelDownload(101));
            MessyUtils.await(telegram.startDownload(CHAT_ID, 101L, 101));
        });

        assertEquals(1, restarts(101));
    }

    @Test
    @DisplayName("A connection lost during a recovery postpones the restart")
    void connectionLostDuringRecoveryPostponesTheRestart() {
        createDownload(101);

        recoverAfter(this::disconnect);
        reconcile(FIVE_MINUTES);
        assertEquals(0, restarts(101));

        connect();
        reconcile(1);
        assertEquals(1, restarts(101));
    }

    @Test
    @DisplayName("Stalled downloads are not restarted while disconnected")
    void stalledDownloadsAreNotRestartedWhileDisconnected() {
        createDownload(101);
        createDownload(102);
        reconcile(FIVE_MINUTES + 1);
        assertEquals(1, restarts(101) + restarts(102));

        disconnect();
        reconcile(FIVE_MINUTES);
        assertEquals(1, restarts(101) + restarts(102));

        connect();
        reconcile(1);
        assertEquals(2, restarts(101) + restarts(102));
    }

    @Test
    @DisplayName("Overlapping reconciliations restart a stalled download once")
    void overlappingReconciliationsRestartOnce() {
        createDownload(101);

        recoverAfter(() -> reconcile(2 * FIVE_MINUTES));

        assertEquals(1, restarts(101));
    }

    @Test
    @DisplayName("A stalled download keeps its slot until TDLib removes it")
    void stalledDownloadKeepsItsSlotUntilTdlibRemovesIt() {
        createDownload(101);
        removalFails = true;

        reconcile(4 * FIVE_MINUTES + 1);
        assertEquals(3, restarts(101));
        assertTrue(isRemovedFromDownloads(101));
        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));

        removalFails = false;
        reconcile(1);
        assertFalse(files.get(101).local.isDownloadingActive);
        assertEquals(FileRecord.DownloadStatus.idle, downloadStatus(101));
    }

    @Test
    @DisplayName("A late update does not reopen a released download")
    void lateUpdateDoesNotReopenAReleasedDownload() {
        createDownload(101);
        createDownload(102);
        deletedMessages.add(101L);
        reconcile(FIVE_MINUTES + 2);
        assertEquals(FileRecord.DownloadStatus.error, downloadStatus(101));

        files.get(101).local.isDownloadingActive = true;
        gateway.emit(updateFile(files.get(101)));
        complete(102);
        assertTrue(eventually(() -> downloadStatus(102) == FileRecord.DownloadStatus.completed));
        assertEquals(FileRecord.DownloadStatus.error, downloadStatus(101));

        files.get(101).local.isDownloadingActive = false;
        deletedMessages.clear();
        MessyUtils.await(telegram.startDownload(CHAT_ID, 101L, 101));
        gateway.emit(updateFile(files.get(101)));
        assertTrue(eventually(() -> downloadStatus(101) == FileRecord.DownloadStatus.downloading));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("A late removal does not reset a download that was cancelled and started again")
    void lateRemovalDoesNotResetADownloadStartedAgain(boolean messageDeleted) {
        createDownload(101);
        stallUntilRelease(101, messageDeleted);
        Promise<Void> removal = gateway.delayNext(TdApi.RemoveFileFromDownloads.class);
        Future<Void> release = telegram.reconcileDownloadStatuses();
        assertTrue(eventually(() -> isRemovedFromDownloads(101)));

        deletedMessages.clear();
        MessyUtils.await(telegram.cancelDownload(101));
        startAgain(101);
        removal.complete();
        MessyUtils.await(release);

        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));
    }

    @Test
    @DisplayName("A download is started again after the status of its release is saved")
    void downloadIsStartedAgainAfterItsReleaseIsSaved() throws Exception {
        createDownload(101);
        stallUntilRelease(101, false);
        Promise<Void> statusUpdate = delayStatusUpdate();
        Future<Void> release = telegram.reconcileDownloadStatuses();
        assertTrue(eventually(() -> statusUpdateRequested));

        Future<Void> cancellation = telegram.cancelDownload(101);
        Thread.sleep(500);
        assertFalse(cancellation.isComplete());

        statusUpdate.complete();
        MessyUtils.await(cancellation);
        startAgain(101);
        MessyUtils.await(release);
        assertEquals(FileRecord.DownloadStatus.downloading, downloadStatus(101));
    }

    @Test
    @DisplayName("A released thumbnail can be downloaded again")
    void releasedThumbnailCanBeDownloadedAgain() {
        createDownload(101);
        stallUntilRelease(101, false);
        reconcile(1);
        assertEquals(FileRecord.DownloadStatus.idle, downloadStatus(101));

        FileRecord thumbnail = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId("file-101"));
        MessyUtils.await(telegram.downloadThumbnail(CHAT_ID, 101L, thumbnail));
        gateway.emit(updateFile(files.get(101)));

        assertTrue(eventually(() -> downloadStatus(101) == FileRecord.DownloadStatus.downloading));
    }

    private void stallUntilRelease(int id, boolean messageDeleted) {
        if (messageDeleted) {
            deletedMessages.add((long) id);
        }
        reconcile(messageDeleted ? FIVE_MINUTES : 4 * FIVE_MINUTES);
        assertFalse(isRemovedFromDownloads(id));
    }

    private void startAgain(int id) {
        MessyUtils.await(telegram.startDownload(CHAT_ID, (long) id, id));
        gateway.emit(updateFile(files.get(id)));
        assertTrue(eventually(() -> downloadStatus(id) == FileRecord.DownloadStatus.downloading));
    }

    private Promise<Void> delayStatusUpdate() {
        FileRepository repository = DataVerticle.fileRepository;
        Promise<Void> delay = Promise.promise();
        DataVerticle.fileRepository = (FileRepository) Proxy.newProxyInstance(
                FileRepository.class.getClassLoader(), new Class<?>[]{FileRepository.class},
                (_, method, arguments) -> {
                    if (!method.getName().equals("reconcileDownloadStatus")) {
                        return method.invoke(repository, arguments);
                    }
                    statusUpdateRequested = true;
                    return delay.future().compose(_ -> repository.reconcileDownloadStatus((FileRecord) arguments[0], (int) arguments[1],
                            (FileRecord.DownloadStatus) arguments[2], (String) arguments[3], (Long) arguments[4]));
                });
        return delay;
    }

    private void recoverAfter(Runnable interruption) {
        reconcile(FIVE_MINUTES);
        Promise<Void> messageLookup = gateway.delayNext(TdApi.GetMessage.class);
        Future<Void> recovery = telegram.reconcileDownloadStatuses();
        assertTrue(eventually(() -> gateway.requests().stream().anyMatch(TdApi.GetMessage.class::isInstance)));

        interruption.run();
        messageLookup.complete();

        MessyUtils.await(recovery);
    }

    private void complete(int id) {
        TdApi.LocalFile local = files.get(id).local;
        local.path = "/tmp/file-" + id;
        local.isDownloadingActive = false;
        local.isDownloadingCompleted = true;
        gateway.emit(updateFile(files.get(id)));
    }

    private void connect() {
        gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateReady()));
    }

    private void disconnect() {
        gateway.emit(new TdApi.UpdateConnectionState(new TdApi.ConnectionStateConnecting()));
    }

    private TdApi.Object setActive(int id, boolean active) {
        files.get(id).local.isDownloadingActive = active;
        return new TdApi.Ok();
    }

    private static boolean eventually(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private TdApi.Object respond(TdApi.Function<?> request) {
        return switch (request) {
            case TdApi.AddFileToDownloads add -> setActive(add.fileId, true);
            case TdApi.ToggleDownloadIsPaused toggle -> setActive(toggle.fileId, !toggle.isPaused);
            case TdApi.RemoveFileFromDownloads _ when removalFails -> new TdApi.Error(500, "Request aborted");
            case TdApi.RemoveFileFromDownloads remove -> setActive(remove.fileId, false);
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
