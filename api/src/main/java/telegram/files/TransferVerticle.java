package telegram.files;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.log.Log;
import cn.hutool.log.LogFactory;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.json.JsonObject;
import org.jooq.lambda.tuple.Tuple3;
import telegram.files.repository.FileRecord;
import telegram.files.repository.SettingAutoRecords;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

public class TransferVerticle extends AbstractVerticle {
    private static final Log log = LogFactory.get();

    private static final int HISTORY_SCAN_INTERVAL = 2 * 60 * 1000;

    private static final int TRANSFER_INTERVAL = 3 * 1000;

    private static final int MAX_LOOKUPS_PER_INTERVAL = 100;

    private static final long MAX_RETRY_DELAY = 5 * 60 * 1000;

    private final SettingAutoRecords autoRecords;

    private final Map<String, Transfer> transfers = new HashMap<>();

    private final BlockingQueue<WaitingTransferFile> waitingTransferFiles = new LinkedBlockingQueue<>();

    private final Map<String, Lookup> completedFiles = new LinkedHashMap<>();

    private boolean isQueueingCompletedFiles = false;

    private volatile boolean isStopped = false;

    private WorkerExecutor transferExecutor;

    private Future<Void> currentTransfer = Future.succeededFuture();

    public TransferVerticle() {
        this.autoRecords = AutomationsHolder.INSTANCE.autoRecords();
        AutomationsHolder.INSTANCE.registerOnRemoveListener(removedItems -> removedItems.forEach(item -> {
            waitingTransferFiles.removeIf(waitingTransferFile -> waitingTransferFile.uniqueId().equals(item.uniqueKey()));
            transfers.remove(item.uniqueKey());
        }));
    }

    @Override
    public void start(Promise<Void> startPromise) {
        transferExecutor = vertx.createSharedWorkerExecutor("transfer", 1, 1, TimeUnit.DAYS);
        AutomationsHolder.INSTANCE.queue().transfers().forEach(uniqueId -> completedFiles.putIfAbsent(uniqueId, Lookup.FIRST));
        initEventConsumer().onSuccess(_ -> {
            vertx.setPeriodic(0, HISTORY_SCAN_INTERVAL, _ -> addHistoryFiles());
            vertx.setPeriodic(0, TRANSFER_INTERVAL, _ -> queueCompletedFiles());
            vertx.setPeriodic(0, TRANSFER_INTERVAL, _ -> startTransfer());

            log.info("""
                    Transfer verticle started!
                    |History scan interval: %s ms
                    |Transfer interval: %s ms
                    |Auto chats: %s
                    """.formatted(HISTORY_SCAN_INTERVAL, TRANSFER_INTERVAL, autoRecords.getTransferEnabledItems().size()));

            startPromise.complete();
        }).onFailure(startPromise::fail);
    }

    @Override
    public void stop(Promise<Void> stopPromise) {
        isStopped = true;
        List<String> waitingFiles = Stream.concat(waitingTransferFiles.stream().map(WaitingTransferFile::uniqueId), completedFiles.keySet().stream())
                .distinct()
                .toList();
        AutomationsHolder.INSTANCE.saveWaitingTransfers(waitingFiles)
                .onComplete(_ -> {
                    if (!currentTransfer.isComplete()) {
                        log.info("Wait for transfer to complete");
                    }
                    currentTransfer.onComplete(_ -> {
                        log.info("Transfer verticle stopped");
                        stopPromise.complete();
                    });
                });
    }

    private Future<Void> initEventConsumer() {
        vertx.eventBus().consumer(EventEnum.TELEGRAM_EVENT.address(), message -> {
            JsonObject jsonObject = (JsonObject) message.body();
            EventPayload payload = jsonObject.getJsonObject("payload").mapTo(EventPayload.class);
            if (payload == null || payload.type() != EventPayload.TYPE_FILE_STATUS) {
                return;
            }

            if (payload.data() instanceof Map<?, ?> data
                && FileRecord.DownloadStatus.completed.name().equals(data.get("downloadStatus"))) {
                completedFiles.putIfAbsent((String) data.get("uniqueId"), Lookup.FIRST);
            }
        });

        return Future.succeededFuture();
    }

    private void queueCompletedFiles() {
        if (isQueueingCompletedFiles) {
            return;
        }
        isQueueingCompletedFiles = true;
        try {
            for (String uniqueId : nextCompletedFiles()) {
                try {
                    queueCompletedFile(uniqueId);
                    completedFiles.remove(uniqueId);
                } catch (Exception e) {
                    retryLookup(uniqueId, e);
                    return;
                }
            }
        } finally {
            isQueueingCompletedFiles = false;
        }
    }

    private List<String> nextCompletedFiles() {
        long now = System.currentTimeMillis();
        return completedFiles.entrySet().stream()
                .filter(entry -> entry.getValue().notBefore() <= now)
                .limit(MAX_LOOKUPS_PER_INTERVAL)
                .map(Map.Entry::getKey)
                .toList();
    }

    private void retryLookup(String uniqueId, Throwable cause) {
        Lookup previous = completedFiles.remove(uniqueId);
        Lookup lookup = (previous == null ? Lookup.FIRST : previous).afterFailure();
        completedFiles.put(uniqueId, lookup);
        log.error(cause, "Failed to look up file %s for transfer, failures: %d".formatted(uniqueId, lookup.failures()));
    }

    private void queueCompletedFile(String uniqueId) {
        FileRecord fileRecord = Future.await(DataVerticle.fileRepository.getByUniqueId(uniqueId));
        if (fileRecord == null || "thumbnail".equals(fileRecord.type())) {
            // Thumbnails are internal preview files; never transfer them.
            return;
        }

        SettingAutoRecords.Automation automation = Future.await(AutomationsHolder.INSTANCE.getTransferAutomation(fileRecord));
        if (automation == null || getTransfer(automation) == null) {
            return;
        }

        if (addWaitingTransferFile(automation.telegramId, automation.chatId, fileRecord.uniqueId())) {
            log.debug("Add file to transfer queue: %s".formatted(fileRecord.uniqueId()));
        }
    }

    private void addHistoryFiles() {
        if (CollUtil.isEmpty(autoRecords.automations)) {
            return;
        }
        log.trace("Start scan history files for transfer");
        for (SettingAutoRecords.Automation automation : autoRecords.automations) {
            if (!automation.transfer.enabled
                || !automation.transfer.rule.transferHistory
                || automation.isComplete(SettingAutoRecords.HISTORY_TRANSFER_STATE)) {
                continue;
            }
            Transfer transfer = getTransfer(automation);
            if (transfer == null) {
                continue;
            }
            Tuple3<List<FileRecord>, Long, Long> filesTuple = Future.await(DataVerticle.fileRepository.getFiles(automation.chatId,
                    Map.of("downloadStatus", FileRecord.DownloadStatus.completed.name(),
                            "transferStatus", FileRecord.TransferStatus.idle.name()
                    )
            ));
            List<FileRecord> files = filesTuple.v1;
            if (CollUtil.isEmpty(files)) {
                log.debug("No history files found for transfer: %s".formatted(automation.uniqueKey()));
                automation.complete(SettingAutoRecords.HISTORY_TRANSFER_STATE);
                continue;
            }

            int count = 0;
            for (FileRecord fileRecord : files) {
                if ("thumbnail".equals(fileRecord.type())) {
                    // Thumbnails are internal preview files; never transfer them.
                    continue;
                }
                if (addWaitingTransferFile(fileRecord)) {
                    count++;
                }
            }

            if (count > 0) {
                log.info("Add history files to transfer queue: %s".formatted(count));
                break;
            }
        }
    }

    private boolean addWaitingTransferFile(FileRecord fileRecord) {
        return addWaitingTransferFile(fileRecord.telegramId(), fileRecord.chatId(), fileRecord.uniqueId());
    }

    private boolean addWaitingTransferFile(long telegramId, long chatId, String uniqueId) {
        WaitingTransferFile waitingTransferFile = new WaitingTransferFile(telegramId, chatId, uniqueId);
        if (!waitingTransferFiles.contains(waitingTransferFile)) {
            waitingTransferFiles.add(waitingTransferFile);
            return true;
        }
        return false;
    }

    private Transfer getTransfer(SettingAutoRecords.Automation automation) {
        if (automation == null || !automation.transfer.enabled) {
            return null;
        }

        SettingAutoRecords.TransferRule transferRule = automation.transfer.rule;

        if (transfers.containsKey(automation.uniqueKey())) {
            Transfer transfer = transfers.get(automation.uniqueKey());
            if (!transfer.isRuleUpdated(transferRule)) {
                return transfer;
            } else {
                log.debug("Transfer rule updated: %s".formatted(automation.uniqueKey()));
                transfers.remove(automation.uniqueKey());
            }
        }

        return transfers.computeIfAbsent(automation.uniqueKey(), _ -> {
            Transfer transfer = Transfer.create(transferRule);
            transfer.transferStatusUpdated = updated ->
                    updateTransferStatus(updated.fileRecord(), updated.transferStatus(), updated.localPath());
            return transfer;
        });
    }

    private void startTransfer() {
        if (isStopped || !currentTransfer.isComplete()) {
            return;
        }
        WaitingTransferFile waitingTransferFile = waitingTransferFiles.peek();
        if (waitingTransferFile == null) {
            log.trace("No file to transfer");
            return;
        }
        Transfer transfer = transfers.get("%d:%d".formatted(waitingTransferFile.telegramId(), waitingTransferFile.chatId()));
        if (transfer == null) {
            waitingTransferFiles.remove(waitingTransferFile);
            return;
        }
        currentTransfer = DataVerticle.fileRepository.getByUniqueId(waitingTransferFile.uniqueId())
                .onFailure(e -> retryLookup(waitingTransferFile.uniqueId(), e))
                .compose(fileRecord -> {
                    if (fileRecord == null) {
                        log.error("File not found: %s".formatted(waitingTransferFile.uniqueId()));
                        return Future.succeededFuture();
                    }
                    return transfer(fileRecord, transfer)
                            .onFailure(e -> log.error(e, "Transfer error"));
                })
                .onComplete(_ -> waitingTransferFiles.remove(waitingTransferFile));
    }

    private Future<Void> transfer(FileRecord fileRecord, Transfer transfer) {
        if (!fileRecord.isDownloadStatus(FileRecord.DownloadStatus.completed)
            || StrUtil.isBlank(fileRecord.localPath())) {
            log.warn("File {} is not downloaded yet", fileRecord.id());
            return Future.succeededFuture();
        }
        if (fileRecord.transferStatus() != null
            && !fileRecord.isTransferStatus(FileRecord.TransferStatus.idle)) {
            log.debug("File {} transfer status is not idle: {}", fileRecord.id(), fileRecord.transferStatus());
            return Future.succeededFuture();
        }

        return transferExecutor.executeBlocking(() -> {
            transfer.transfer(fileRecord);
            return null;
        });
    }

    private void updateTransferStatus(FileRecord fileRecord, FileRecord.TransferStatus transferStatus, String localPath) {
        MessyUtils.await(DataVerticle.fileRepository.updateTransferStatus(fileRecord.uniqueId(), transferStatus, localPath)
                .onSuccess(fileUpdated -> {
                    if (fileUpdated != null && !fileUpdated.isEmpty()) {
                        EventPayload payload = EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                                .put("fileId", fileRecord.id())
                                .put("uniqueId", fileRecord.uniqueId())
                                .put("transferStatus", fileUpdated.getString("transferStatus"))
                                .put("localPath", fileUpdated.getString("localPath"))
                        );
                        vertx.eventBus().publish(EventEnum.TELEGRAM_EVENT.address(),
                                JsonObject.of("telegramId", fileRecord.telegramId(), "payload", JsonObject.mapFrom(payload))
                        );
                    }
                }));
    }

    private record WaitingTransferFile(long telegramId, long chatId, String uniqueId) {
    }

    private record Lookup(int failures, long notBefore) {

        private static final Lookup FIRST = new Lookup(0, 0);

        private Lookup afterFailure() {
            long delay = Math.min(MAX_RETRY_DELAY, (long) TRANSFER_INTERVAL << Math.min(failures, 10));
            return new Lookup(failures + 1, System.currentTimeMillis() + delay);
        }
    }
}
