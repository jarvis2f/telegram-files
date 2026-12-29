package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import telegram.files.repository.FileRecord;
import telegram.files.repository.SettingAutoRecords;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@ExtendWith(VertxExtension.class)
public class TransferVerticleTest {

    private static final long TELEGRAM_ID = 1;

    private static final long CHAT_ID = 100;

    @TempDir
    private Path sourceDirectory;

    @TempDir
    private Path destinationDirectory;

    @BeforeEach
    void setUp(Vertx vertx, VertxTestContext testContext) {
        AutomationsHolder.INSTANCE.autoRecords().add(transferAutomation());
        vertx.deployVerticle(new DataVerticle())
                .onSuccess(_ -> DataVerticle.fileRepository = spy(DataVerticle.fileRepository))
                .onComplete(testContext.succeedingThenComplete());
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        AutomationsHolder.INSTANCE.autoRecords().remove(TELEGRAM_ID, CHAT_ID);
        DataVerticleTest.clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("Files completed during a long transfer are transferred afterwards")
    void filesCompletedDuringALongTransferAreTransferred(Vertx vertx) throws Exception {
        createDownloadedFile(1, "first");
        createDownloadedFile(2, "last");
        CountDownLatch transferStarted = new CountDownLatch(1);
        CountDownLatch releaseTransfer = new CountDownLatch(1);
        doAnswer(invocation -> {
            transferStarted.countDown();
            assertTrue(releaseTransfer.await(30, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(DataVerticle.fileRepository)
                .updateTransferStatus(eq("first"), eq(FileRecord.TransferStatus.transferring), any());

        MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        publishCompleted(vertx, "first");
        assertTrue(transferStarted.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < 3000; i++) {
            publishCompleted(vertx, "unrelated-" + i % 50);
        }
        publishCompleted(vertx, "last");
        verify(DataVerticle.fileRepository, after(7000).never()).updateTransferStatus(eq("last"), any(), any());
        releaseTransfer.countDown();

        assertTrue(eventually(() -> Files.exists(destinationDirectory.resolve("first"))));
        assertTrue(eventually(() -> Files.exists(destinationDirectory.resolve("last"))));
    }

    @Test
    @DisplayName("Stopping waits for the transfer in progress")
    void stoppingWaitsForTheTransferInProgress(Vertx vertx) throws Exception {
        createDownloadedFile(1, "file");
        CountDownLatch transferStarted = new CountDownLatch(1);
        CountDownLatch releaseTransfer = new CountDownLatch(1);
        doAnswer(invocation -> {
            transferStarted.countDown();
            assertTrue(releaseTransfer.await(30, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(DataVerticle.fileRepository)
                .updateTransferStatus(eq("file"), eq(FileRecord.TransferStatus.transferring), any());
        String deploymentId = MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        publishCompleted(vertx, "file");
        assertTrue(transferStarted.await(10, TimeUnit.SECONDS));

        Future<Void> stopped = vertx.undeploy(deploymentId);
        Thread.sleep(1000);
        assertFalse(stopped.isComplete());
        releaseTransfer.countDown();

        assertTrue(eventually(stopped::succeeded));
        FileRecord fileRecord = MessyUtils.await(DataVerticle.fileRepository.getByUniqueId("file"));
        assertTrue(fileRecord.isTransferStatus(FileRecord.TransferStatus.completed));
    }

    @Test
    @DisplayName("A completed file is queued after a failed lookup")
    void completedFileIsQueuedAfterAFailedLookup(Vertx vertx) throws Exception {
        createDownloadedFile(1, "file");
        doReturn(Future.failedFuture("lookup failed"))
                .doReturn(Future.failedFuture("lookup failed"))
                .doCallRealMethod()
                .when(DataVerticle.fileRepository).getByUniqueId("file");

        MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        publishCompleted(vertx, "file");

        assertTrue(eventually(() -> Files.exists(destinationDirectory.resolve("file"))));
    }

    @Test
    @DisplayName("A waiting file is transferred after a failed lookup")
    void waitingFileIsTransferredAfterAFailedLookup(Vertx vertx) throws Exception {
        createDownloadedFile(1, "file");
        doCallRealMethod()
                .doReturn(Future.failedFuture("lookup failed"))
                .doCallRealMethod()
                .when(DataVerticle.fileRepository).getByUniqueId("file");

        MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        publishCompleted(vertx, "file");

        assertTrue(eventually(() -> Files.exists(destinationDirectory.resolve("file"))));
    }

    @Test
    @DisplayName("A burst of completed files is looked up over several intervals")
    void burstOfCompletedFilesIsLookedUpOverSeveralIntervals(Vertx vertx) throws Exception {
        Queue<Long> lookups = new ConcurrentLinkedQueue<>();
        doAnswer(invocation -> {
            lookups.add(System.nanoTime());
            return invocation.callRealMethod();
        }).when(DataVerticle.fileRepository).getByUniqueId(anyString());

        MessyUtils.await(vertx.deployVerticle(new TransferVerticle(), Config.VIRTUAL_THREAD_DEPLOYMENT_OPTIONS));
        for (int i = 0; i < 250; i++) {
            publishCompleted(vertx, "unrelated-" + i);
        }

        assertTrue(eventually(() -> lookups.size() == 250));
        List<Long> times = List.copyOf(lookups);
        assertTrue(times.getLast() - times.getFirst() > TimeUnit.SECONDS.toNanos(5));
    }

    private void createDownloadedFile(int id, String uniqueId) throws IOException {
        Path file = Files.writeString(sourceDirectory.resolve(uniqueId), uniqueId);
        MessyUtils.await(DataVerticle.fileRepository.create(new FileRecord(
                id, uniqueId, TELEGRAM_ID, CHAT_ID, id, 0, 1, false, 1, 0, "file", null, uniqueId, null, null, null, null,
                file.toString(), FileRecord.DownloadStatus.completed.name(), FileRecord.TransferStatus.idle.name(),
                0, null, null, 0, 0, 0
        )));
    }

    private void publishCompleted(Vertx vertx, String uniqueId) {
        EventPayload payload = EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                .put("uniqueId", uniqueId)
                .put("downloadStatus", FileRecord.DownloadStatus.completed.name()));
        vertx.eventBus().publish(EventEnum.TELEGRAM_EVENT.address(),
                JsonObject.of("telegramId", TELEGRAM_ID, "payload", JsonObject.mapFrom(payload)));
    }

    private boolean eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private SettingAutoRecords.Automation transferAutomation() {
        SettingAutoRecords.TransferRule rule = new SettingAutoRecords.TransferRule();
        rule.destination = destinationDirectory.toString();
        rule.transferPolicy = Transfer.TransferPolicy.DIRECT;
        rule.duplicationPolicy = Transfer.DuplicationPolicy.OVERWRITE;
        SettingAutoRecords.Automation automation = new SettingAutoRecords.Automation();
        automation.telegramId = TELEGRAM_ID;
        automation.chatId = CHAT_ID;
        automation.transfer = new SettingAutoRecords.TransferConfig();
        automation.transfer.enabled = true;
        automation.transfer.rule = rule;
        return automation;
    }
}
