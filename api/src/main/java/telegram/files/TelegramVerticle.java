package telegram.files;


import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.codec.Base64;
import cn.hutool.core.convert.Convert;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.ArrayUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.log.Log;
import cn.hutool.log.LogFactory;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.VertxException;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.drinkless.tdlib.TdApi;
import org.jooq.lambda.tuple.Tuple;
import org.jooq.lambda.tuple.Tuple2;
import telegram.files.repository.*;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public class TelegramVerticle extends AbstractVerticle {

    private static final Log log = LogFactory.get();

    public TelegramGateway client;

    private volatile TelegramGateway tdlibClient;

    private final TelegramGatewayFactory gatewayFactory;

    private TelegramChats telegramChats;

    public volatile boolean authorized = false;

    public TdApi.AuthorizationState lastAuthorizationState;

    public String rootPath;

    private String proxyName;

    private String rootId;

    private boolean needDelete = false;

    public TelegramRecord telegramRecord;

    private AvgSpeed avgSpeed = new AvgSpeed();

    private long avgSpeedPersistenceTimerId;

    private long downloadStatusReconciliationTimerId;

    private volatile TdApi.ConnectionState lastConnectionState;

    private static final int STALLED_DOWNLOAD_PASSES = 10;

    private static final int MAX_DOWNLOAD_RESTARTS = 3;

    private final Map<String, DownloadProgress> downloadProgress = new ConcurrentHashMap<>();

    private final Map<String, DownloadProgress> downloadRecoveries = new ConcurrentHashMap<>();

    private final Map<String, DownloadRelease> downloadReleases = new ConcurrentHashMap<>();

    private record DownloadProgress(long downloadedSize, int idlePasses, int restarts) {
    }

    private static final class DownloadRelease {

        private final Promise<Void> settled = Promise.promise();

        private boolean superseded;

        private boolean updating;

        synchronized boolean startUpdate() {
            updating = !superseded;
            return updating;
        }

        synchronized Future<Void> supersede() {
            superseded = true;
            return updating ? settled.future() : Future.succeededFuture();
        }

        void settle() {
            settled.complete();
        }
    }

    private long lastFileEventTime;

    private long lastFileDownloadEventTime;

    private enum ClientLifecycle { STARTING, ACTIVE, STOPPING, SLEEPING, CLOSED }

    private final Object lifecycleLock = new Object();
    private final Set<String> frontendSessions = new HashSet<>();
    private ClientLifecycle clientLifecycle = ClientLifecycle.STARTING;
    private Promise<Void> readyPromise = Promise.promise();
    private Promise<Void> closePromise;
    private int activeRequests;
    private int idleTimeoutMinutes = 0;
    private long idleSleepTimerId;
    private boolean idleClose;
    private boolean permanentClose;
    private boolean wakeAfterClose;
    private boolean downloadsActive;

    public TelegramVerticle(String rootPath) {
        this(rootPath, TelegramGatewayFactory.tdlib());
    }

    TelegramVerticle(String rootPath, TelegramGatewayFactory gatewayFactory) {
        this.rootPath = rootPath;
        this.gatewayFactory = Objects.requireNonNull(gatewayFactory, "gatewayFactory");
    }

    public TelegramVerticle(TelegramRecord telegramRecord) {
        this(telegramRecord, TelegramGatewayFactory.tdlib());
    }

    TelegramVerticle(TelegramRecord telegramRecord, TelegramGatewayFactory gatewayFactory) {
        this.telegramRecord = telegramRecord;
        this.rootPath = telegramRecord.rootPath();
        this.proxyName = telegramRecord.proxy();
        this.gatewayFactory = Objects.requireNonNull(gatewayFactory, "gatewayFactory");
    }

    public String getRootId() {
        if (StrUtil.isNotBlank(this.rootId)) return rootId;

        this.rootId = StrUtil.subAfter(this.rootPath, '-', true);
        return this.rootId;
    }

    public Object getId() {
        return telegramRecord == null ? this.getRootId() : telegramRecord.id();
    }

    public void setProxy(String proxyName) {
        this.proxyName = proxyName;
    }

    @Override
    public void start(Promise<Void> startPromise) {
        initializeTelegramGateway();
        Future.all(initEventConsumer(), initAvgSpeed(), initIdleSleep())
                .compose(_ -> this.enableProxy(this.proxyName, tdlibClient))
                .compose(_ -> this.initDownloadStatusReconciliation())
                .onSuccess(_ -> startPromise.complete())
                .onFailure(startPromise::fail);
    }

    void initializeTelegramGateway() {
        synchronized (lifecycleLock) {
            clientLifecycle = ClientLifecycle.STARTING;
            if (readyPromise.future().isComplete()) readyPromise = Promise.promise();
        }
        tdlibClient = gatewayFactory.create();
        if (client == null) {
            client = new ManagedTelegramGateway(
                    this::wake,
                    () -> tdlibClient,
                    this::onRequestStarted,
                    this::onRequestFinished
            );
        }
        telegramChats = new TelegramChats(client);
        TelegramUpdateHandler telegramUpdateHandler = new TelegramUpdateHandler();
        telegramUpdateHandler.setOnAuthorizationStateUpdated(this::onAuthorizationStateUpdated);
        telegramUpdateHandler.setOnFileUpdated(this::onFileUpdated);
        telegramUpdateHandler.setOnFileDownloadsUpdated(this::onFileDownloadsUpdated);
        telegramUpdateHandler.setOnChatUpdated(telegramChats::onChatUpdated);
        telegramUpdateHandler.setOnMessageReceived(this::onMessageReceived);
        telegramUpdateHandler.setOnConnectionStateUpdated(this::onConnectionStateUpdated);

        tdlibClient.initialize(telegramUpdateHandler, this::handleException, this::handleException);
    }

    TelegramGateway tdlibClient() {
        return tdlibClient;
    }

    @Override
    public void stop(Promise<Void> stopPromise) {
        this.close(false)
                .otherwiseEmpty()
                .onComplete(stopPromise);
    }

    public Future<Void> close(boolean needDelete) {
        cancelIdleSleepTimer();
        if (downloadStatusReconciliationTimerId != 0) {
            vertx.cancelTimer(downloadStatusReconciliationTimerId);
            downloadStatusReconciliationTimerId = 0;
        }
        Future<Void> closed;
        synchronized (lifecycleLock) {
            this.needDelete = needDelete;
            permanentClose = true;
            idleClose = false;
            wakeAfterClose = false;
            if (clientLifecycle == ClientLifecycle.CLOSED) return Future.succeededFuture();
            if (clientLifecycle == ClientLifecycle.SLEEPING) {
                clientLifecycle = ClientLifecycle.CLOSED;
                return needDelete ? deleteAccountData() : Future.succeededFuture();
            }
            if (clientLifecycle == ClientLifecycle.STOPPING && closePromise != null) return closePromise.future();
            clientLifecycle = ClientLifecycle.STOPPING;
            closePromise = Promise.promise();
            closed = closePromise.future();
        }
        tdlibClient.execute(new TdApi.Close())
                .onFailure(this::handleCloseFailure);
        return closed;
    }

    public Future<Void> wake() {
        boolean initialize = false;
        Future<Void> future;
        synchronized (lifecycleLock) {
            cancelIdleSleepTimerLocked();
            switch (clientLifecycle) {
                case ACTIVE -> { return Future.succeededFuture(); }
                case STARTING -> {
                    // A new, not-yet-registered account must be able to submit login details before
                    // AuthorizationStateReady can ever be reached.
                    return telegramRecord == null ? Future.succeededFuture() : readyPromise.future();
                }
                case STOPPING -> {
                    if (!permanentClose) wakeAfterClose = true;
                    return readyPromise.future();
                }
                case SLEEPING -> {
                    readyPromise = Promise.promise();
                    clientLifecycle = ClientLifecycle.STARTING;
                    initialize = true;
                    future = readyPromise.future();
                }
                case CLOSED -> { return Future.failedFuture("Telegram account is closed"); }
                default -> throw new IllegalStateException("Unsupported TDLib lifecycle state");
            }
        }
        if (initialize) initializeTelegramGateway();
        return future;
    }

    public void retainFrontendSession(String sessionId) {
        synchronized (lifecycleLock) {
            frontendSessions.add(sessionId);
            cancelIdleSleepTimerLocked();
        }
        wake().onFailure(e -> log.warn("[%s] Failed to wake TDLib for frontend: %s"
                .formatted(getRootId(), e.getMessage())));
    }

    public void releaseFrontendSession(String sessionId) {
        synchronized (lifecycleLock) {
            frontendSessions.remove(sessionId);
        }
        refreshIdlePolicy();
    }

    public void refreshIdlePolicy() {
        if (hasSleepBlockingAutomationEnabled()) {
            cancelIdleSleepTimer();
            wake().onFailure(e -> log.warn("[%s] Failed to keep TDLib awake for automation: %s"
                    .formatted(getRootId(), e.getMessage())));
            return;
        }
        scheduleIdleSleep();
    }

    public boolean isAvailable() {
        synchronized (lifecycleLock) {
            return authorized || (telegramRecord != null && clientLifecycle != ClientLifecycle.CLOSED);
        }
    }

    public boolean check() {
        if (StrUtil.isBlank(this.rootPath) || !FileUtil.exist(this.rootPath)) {
            log.error("[%s] Telegram account is invalid, root path: %s not exist.".formatted(this.getRootId(), this.rootPath));
            return false;
        }
        return true;
    }

    public Future<JsonObject> getTelegramAccount() {
        return Future.future(promise -> {
            // AuthorizationStateClosing is delivered asynchronously. During that small window
            // authorized can still be true while the managed gateway is waiting for the idle
            // close/restart cycle. Account listing must remain a metadata operation and must not
            // block on that lifecycle transition.
            if (!authorized || isSleepingOrWaking()) {
                boolean sleeping = isSleepingOrWaking();
                JsonObject jsonObject = new JsonObject()
                        .put("id", this.getRootId())
                        .put("name", this.getRootId())
                        .put("phoneNumber", "")
                        .put("avatar", "")
                        .put("status", sleeping ? "active" : "inactive")
                        .put("sleeping", sleeping)
                        .put("rootPath", this.rootPath)
                        .put("isPremium", false)
                        .put("lastAuthorizationState", lastAuthorizationState)
                        .put("proxy", this.proxyName);
                if (this.telegramRecord != null) {
                    jsonObject.put("id", Convert.toStr(this.telegramRecord.id()))
                            .put("name", this.telegramRecord.firstName());
                }
                promise.complete(jsonObject);
                return;
            }
            client.execute(new TdApi.GetMe())
                    .onSuccess(user -> {
                        JsonObject result = new JsonObject()
                                .put("id", Convert.toStr(user.id))
                                .put("name", StrUtil.join(user.firstName, " ", user.lastName))
                                .put("phoneNumber", user.phoneNumber)
                                .put("avatar", Base64.encode((byte[]) BeanUtil.getProperty(user, "profilePhoto.minithumbnail.data")))
                                .put("status", "active")
                                .put("rootPath", this.rootPath)
                                .put("isPremium", user.isPremium)
                                .put("proxy", this.proxyName);
                        promise.complete(result);
                    })
                    .onFailure(e -> {
                        log.error("[%s] Failed to get telegram account: %s".formatted(this.getRootId(), e.getMessage()));
                        promise.fail(e);
                    });
        });
    }

    public Future<JsonArray> getChats(Long activatedChatId, String query, boolean archived) {
        return TelegramConverter.convertChat(this.telegramRecord.id(), telegramChats.getChatList(activatedChatId, query, 100, archived));
    }

    public TdApi.Chat getChat(long chatId) {
        return telegramChats.getChat(chatId);
    }

    public Future<JsonObject> getChatFiles(long chatId, Map<String, String> filter) {
        boolean offline = Convert.toBool(filter.get("offline"), false);
        if (offline) {
            return FileRecordRetriever.getFiles(chatId, filter);
        } else {
            long messageThreadId = Convert.toLong(filter.get("messageThreadId"), 0L);
            TdApi.SearchChatMessages searchChatMessages = new TdApi.SearchChatMessages();
            searchChatMessages.chatId = chatId;
            searchChatMessages.query = filter.get("search");
            searchChatMessages.fromMessageId = Convert.toLong(filter.get("fromMessageId"), 0L);
            searchChatMessages.offset = Convert.toInt(filter.get("offset"), 0);
            searchChatMessages.limit = Convert.toInt(filter.get("limit"), 20);
            searchChatMessages.filter = TdApiHelp.getSearchMessagesFilter(filter.get("type"));
            searchChatMessages.topicId = messageThreadId > 0 ? new TdApi.MessageTopicThread(messageThreadId) : null;

            return (Objects.equals(filter.get("downloadStatus"), FileRecord.DownloadStatus.idle.name()) ?
                    this.getIdleChatFiles(searchChatMessages, 0) :
                    client.execute(searchChatMessages))
                    .compose(t -> {
                        preloadThumbnails(t)
                                .onFailure(err -> log.debug("[%s] Preload thumbnails skipped: %s"
                                        .formatted(getRootId(), err.getMessage())));
                        return TelegramConverter.convertFiles(this.telegramRecord.id(), t);
                    });
        }
    }

    private Future<TdApi.FoundChatMessages> getIdleChatFiles(TdApi.SearchChatMessages searchChatMessages, int seq) {
        if (seq != 0) {
            // Increase the limit and reduce the number of requests
            searchChatMessages.limit = 100;
        }
        return client.execute(searchChatMessages)
                .compose(foundChatMessages -> {
                    TdApi.Message[] messages = Stream.of(foundChatMessages.messages)
                            .filter(message ->
                                    TdApiHelp.getFileHandler(message)
                                            .map(TdApiHelp.FileHandler::getFile)
                                            .map(file -> file.local == null || (
                                                    !file.local.isDownloadingActive
                                                    && !file.local.isDownloadingCompleted
                                                    && file.local.downloadedSize == 0
                                            ))
                                            .orElse(false)
                            )
                            .toArray(TdApi.Message[]::new);
                    if (ArrayUtil.isEmpty(messages) && foundChatMessages.nextFromMessageId != 0) {
                        searchChatMessages.fromMessageId = foundChatMessages.nextFromMessageId;
                        return getIdleChatFiles(searchChatMessages, seq + 1);
                    } else {
                        foundChatMessages.messages = messages;
                        return Future.succeededFuture(foundChatMessages);
                    }
                });
    }

    public Future<JsonObject> getChatFilesCount(long chatId) {
        return Future.all(
                Stream.of(new TdApi.SearchMessagesFilterPhotoAndVideo(),
                                new TdApi.SearchMessagesFilterPhoto(),
                                new TdApi.SearchMessagesFilterVideo(),
                                new TdApi.SearchMessagesFilterAudio(),
                                new TdApi.SearchMessagesFilterDocument())
                        .map(filter -> client.execute(
                                                new TdApi.GetChatMessageCount(chatId,
                                                        null,
                                                        filter,
                                                        false)
                                        )
                                        .map(count -> new JsonObject()
                                                .put("type", TdApiHelp.getSearchMessagesFilterType(filter))
                                                .put("count", count.count)
                                        )
                        )
                        .toList()
        ).map(counts -> {
            JsonObject result = new JsonObject();
            counts.<JsonObject>list().forEach(count -> result.put(count.getString("type"), count.getInteger("count")));
            return result;
        });
    }

    public Future<JsonObject> parseLink(String link) {
        return client.execute(new TdApi.GetMessageLinkInfo(link))
                .compose(messageLinkInfo -> {
                    if (messageLinkInfo.message == null) {
                        return Future.failedFuture("Message not found for link: " + link);
                    }
                    return FileRecordRetriever.getAlbumMessages(this.telegramRecord.id(), messageLinkInfo.message);
                })
                .compose(messages -> TelegramConverter.convertFiles(this.telegramRecord.id(), messages)
                        .map(files -> new JsonObject()
                                .put("files", files)
                                .put("count", files.size())
                                .put("size", files.size())
                                .put("nextFromMessageId", 0L) // No next message ID for link parsing
                        ));
    }

    public Future<Tuple2<String, String>> loadPreview(String uniqueId) {
        return DataVerticle.fileRepository
                .getByUniqueId(uniqueId)
                .compose(fileRecord -> {
                    if (fileRecord == null || !fileRecord.isDownloadStatus(FileRecord.DownloadStatus.completed)
                        || !FileUtil.exist(fileRecord.localPath())) {
                        return Future.failedFuture("File not found or not downloaded");
                    }
                    return Future.succeededFuture(Tuple.tuple(fileRecord.localPath(), fileRecord.mimeType()));
                });
    }

    public Future<FileRecord> startDownload(Long chatId, Long messageId, Integer fileId) {
        return Future.all(
                        client.execute(new TdApi.GetFile(fileId)),
                        client.execute(new TdApi.GetMessage(chatId, messageId)),
                        client.execute(new TdApi.GetMessageThread(chatId, messageId), true)
                )
                .compose(results -> {
                    TdApi.File file = results.resultAt(0);
                    return DataVerticle.fileRepository.getByUniqueId(file.remote.uniqueId)
                            .map(fileRecord -> Tuple.tuple(file,
                                    results.<TdApi.Message>resultAt(1),
                                    results.<TdApi.MessageThreadInfo>resultAt(2),
                                    fileRecord
                            ));
                })
                .compose(results -> {
                    TdApi.File file = results.v1;
                    TdApi.Message message = results.v2;
                    TdApi.MessageThreadInfo messageThreadInfo = results.v3;
                    FileRecord dbFileRecord = results.v4;
                    if (file.local != null) {
                        if (file.local.isDownloadingCompleted) {
                            return syncFileDownloadStatus(file, message, messageThreadInfo)
                                    .compose(_ -> DataVerticle.fileRepository.getByUniqueId(file.remote.uniqueId));
                        }
                        if (file.local.isDownloadingActive) {
                            return Future.failedFuture("File is downloading");
                        }
//                        return Future.failedFuture("Unknown file download status");
                    }
                    if (dbFileRecord != null
                        && !dbFileRecord.isDownloadStatus(FileRecord.DownloadStatus.idle)
                        && !dbFileRecord.isDownloadStatus(FileRecord.DownloadStatus.error)) {
                        return Future.failedFuture("File is already downloading or completed");
                    }

                    TdApiHelp.FileHandler<? extends TdApi.MessageContent> fileHandler = TdApiHelp.getFileHandler(message)
                            .orElseThrow(() -> VertxException.noStackTrace("not support message type"));
                    FileRecord fileRecord = fileHandler.convertFileRecord(telegramRecord.id()).withThreadInfo(messageThreadInfo);
                    return DataVerticle.fileRepository.createIfNotExist(fileRecord)
                            .compose(created -> {
                                if (!created) {
                                    return DataVerticle.fileRepository.getByUniqueId(fileRecord.uniqueId())
                                            .compose(current -> updateSource(current, fileRecord));
                                }
                                return Future.succeededFuture();
                            })
                            .compose(ignore -> forgetDownload(fileRecord.uniqueId()))
                            .compose(ignore -> client.execute(new TdApi.AddFileToDownloads(fileId, chatId, messageId, 32)))
                            .onSuccess(ignore -> {
                                sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                                        .put("fileId", fileId)
                                        .put("uniqueId", fileRecord.uniqueId())
                                        .put("downloadStatus", FileRecord.DownloadStatus.downloading)
                                ));

                                downloadThumbnail(chatId, messageId, fileHandler.convertThumbnailRecord(telegramRecord.id()));
                            })
                            .map(fileRecord);
                });
    }

    public Future<Boolean> downloadThumbnail(Long chatId, Long messageId, FileRecord thumbnailRecord) {
        if (thumbnailRecord == null) {
            return Future.succeededFuture(false);
        }
        return DataVerticle.fileRepository.createIfNotExist(thumbnailRecord)
                .compose(created -> {
                    if (!created) {
                        return DataVerticle.fileRepository.updateFileId(telegramRecord.id(), thumbnailRecord.id(), thumbnailRecord.uniqueId());
                    }
                    return Future.succeededFuture();
                })
                .compose(ignore -> {
                    if (thumbnailRecord.isDownloadStatus(FileRecord.DownloadStatus.completed)) {
                        return Future.succeededFuture(false);
                    }
                    return supersedeRelease(thumbnailRecord.uniqueId())
                            .compose(_ -> client.execute(new TdApi.AddFileToDownloads(thumbnailRecord.id(), chatId, messageId, 32)))
                            .map(true);
                })
                .onSuccess(download -> {
                    if (download) {
                        log.debug("[%s] Download thumbnail: %s".formatted(this.getRootId(), thumbnailRecord.uniqueId()));
                    }
                });
    }

    /**
     * Eagerly downloads the lightweight thumbnails for the given messages so previews are crisp
     * while browsing, without having to download the full media. Fire-and-forget: already
     * downloaded thumbnails are skipped by {@link #downloadThumbnail}.
     */
    private static final int MAX_PRELOAD_THUMBNAILS = 30;

    private static final int PRELOAD_THUMBNAIL_CONCURRENCY = 3;

    Future<Void> preloadThumbnails(TdApi.FoundChatMessages foundChatMessages) {
        if (foundChatMessages == null || foundChatMessages.messages == null || telegramRecord == null) {
            return Future.succeededFuture();
        }
        return DataVerticle.settingRepository.<Boolean>getByKey(SettingKey.thumbnailAutoLoad)
                .compose(autoLoad -> {
                    if (!Boolean.TRUE.equals(autoLoad)) {
                        return Future.succeededFuture();
                    }
                    startPreloadThumbnails(foundChatMessages);
                    return Future.succeededFuture();
                });
    }

    private void startPreloadThumbnails(TdApi.FoundChatMessages foundChatMessages) {
        // Collect at most MAX_PRELOAD_THUMBNAILS thumbnail records for this page, then download them
        // with bounded concurrency, so opening large pages or fast scrolling can't burst TDLib, the
        // DB and websocket with one download per message.
        List<FileRecord> thumbnails = new ArrayList<>();
        for (TdApi.Message message : foundChatMessages.messages) {
            if (thumbnails.size() >= MAX_PRELOAD_THUMBNAILS) {
                break;
            }
            FileRecord thumbnailRecord = TdApiHelp.getFileHandler(message)
                    .map(fileHandler -> fileHandler.convertThumbnailRecord(telegramRecord.id()))
                    .orElse(null);
            if (thumbnailRecord != null) {
                thumbnails.add(thumbnailRecord);
            }
        }
        if (thumbnails.isEmpty()) {
            return;
        }
        AtomicInteger index = new AtomicInteger(0);
        for (int i = 0; i < Math.min(PRELOAD_THUMBNAIL_CONCURRENCY, thumbnails.size()); i++) {
            preloadNextThumbnail(thumbnails, index);
        }
    }

    private void preloadNextThumbnail(List<FileRecord> thumbnails, AtomicInteger index) {
        int i = index.getAndIncrement();
        if (i >= thumbnails.size()) {
            return;
        }
        FileRecord thumbnailRecord = thumbnails.get(i);
        downloadThumbnail(thumbnailRecord.chatId(), thumbnailRecord.messageId(), thumbnailRecord)
                .onFailure(err -> log.debug("[%s] Preload thumbnail failed for %s: %s"
                        .formatted(getRootId(), thumbnailRecord.uniqueId(), err.getMessage())))
                .onComplete(_ -> preloadNextThumbnail(thumbnails, index));
    }

    public Future<Void> cancelDownload(Integer fileId) {
        return client.execute(new TdApi.GetFile(fileId))
                .compose(file -> forgetDownload(file.remote.uniqueId)
                        .compose(_ -> DataVerticle.fileRepository.updateFileId(telegramRecord.id(), file.id, file.remote.uniqueId))
                        .map(file)
                )
                .compose(file -> {
                    if (file.local == null) {
                        return Future.failedFuture("File not started downloading");
                    }

                    return client.execute(new TdApi.RemoveFileFromDownloads(fileId, false), true)
                            .map(file);
                })
                .compose(file -> client.execute(new TdApi.DeleteFile(fileId)).map(file))
                .compose(file -> DataVerticle.fileRepository.deleteByUniqueId(file.remote.uniqueId).map(file))
                .onSuccess(file ->
                        sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                                .put("fileId", fileId)
                                .put("uniqueId", file.remote.uniqueId)
                                .put("downloadStatus", FileRecord.DownloadStatus.idle)
                        )))
                .mapEmpty();
    }

    public Future<Void> togglePauseDownload(Integer fileId, boolean isPaused) {
        return client.execute(new TdApi.GetFile(fileId))
                .compose(file -> forgetDownload(file.remote.uniqueId)
                        .compose(_ -> DataVerticle.fileRepository.updateFileId(telegramRecord.id(), file.id, file.remote.uniqueId))
                        .map(file)
                )
                .compose(file -> {
                    if (file.local == null) {
                        return Future.failedFuture("File not started downloading");
                    }
                    if (file.local.isDownloadingCompleted) {
                        return syncFileDownloadStatus(file, null, null).mapEmpty();
                    }
                    if (isPaused && !file.local.isDownloadingActive) {
                        return Future.failedFuture("File is not downloading");
                    }
                    if (!isPaused && file.local.isDownloadingActive) {
                        return Future.failedFuture("File is downloading");
                    }
                    if (!isPaused && !file.local.canBeDeleted) {
                        // Maybe the file is not exist, so we need to redownload it
                        return DataVerticle.fileRepository.getByUniqueId(file.remote.uniqueId)
                                .compose(fileRecord ->
                                        client.execute(new TdApi.AddFileToDownloads(fileId, fileRecord.chatId(), fileRecord.messageId(), 32)))
                                .mapEmpty();
                    }

                    return client.execute(new TdApi.ToggleDownloadIsPaused(fileId, isPaused));
                })
                .mapEmpty();
    }

    public Future<Void> removeFile(Integer fileId, String uniqueId) {
        return client.execute(new TdApi.GetFile(fileId))
                .otherwise((TdApi.File) null)
                .compose(file -> forgetDownload(uniqueId).map(file))
                .compose(file -> file == null || file.remote == null || !uniqueId.equals(file.remote.uniqueId)
                        ? Future.succeededFuture(file)
                        : client.execute(new TdApi.RemoveFileFromDownloads(fileId, false), true).map(file))
                .compose(file -> DataVerticle.fileRepository
                        .getByUniqueId(uniqueId)
                        .map(fileRecord -> Tuple.tuple(file, fileRecord))
                )
                .compose(tuple2 -> {
                    TdApi.File file = tuple2.v1;
                    FileRecord fileRecord = tuple2.v2;
                    if (fileRecord == null) {
                        return Future.failedFuture("File not found");
                    }

                    if (fileRecord.isTransferStatus(FileRecord.TransferStatus.completed)) {
                        if (FileUtil.del(fileRecord.localPath())) {
                            log.debug("[%s] Remove file success: %s".formatted(this.getRootId(), fileRecord.localPath()));
                        }
                    }

                    if (file != null && file.local != null && StrUtil.isNotBlank(file.local.path)) {
                        return client.execute(new TdApi.DeleteFile(fileId))
                                .map(file);
                    } else if (!fileRecord.isTransferStatus(FileRecord.TransferStatus.completed)
                               && StrUtil.isNotBlank(fileRecord.localPath())) {
                        if (FileUtil.del(fileRecord.localPath())) {
                            log.debug("[%s] Remove file success: %s".formatted(this.getRootId(), fileRecord.localPath()));
                        }
                    }
                    return Future.succeededFuture(file);
                })
                .compose(file -> DataVerticle.fileRepository.deleteByUniqueId(uniqueId).map(file))
                .onSuccess(_ -> sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, new JsonObject()
                        .put("fileId", fileId)
                        .put("uniqueId", uniqueId)
                        .put("removed", true)
                )))
                .mapEmpty();
    }

    public Future<Void> updateAutoSettings(Long chatId, JsonObject params) {
        return DataVerticle.settingRepository.<SettingAutoRecords>getByKey(SettingKey.automation)
                .compose(settingAutoRecords -> {
                    if (settingAutoRecords == null) {
                        settingAutoRecords = new SettingAutoRecords();
                    }
                    SettingAutoRecords.Automation automation = params.mapTo(SettingAutoRecords.Automation.class);
                    boolean hasEnabled = automation.preload.enabled
                                         || automation.download.enabled
                                         || automation.transfer.enabled;

                    if (settingAutoRecords.exists(this.telegramRecord.id(), chatId) && !hasEnabled) {
                        settingAutoRecords.remove(this.telegramRecord.id(), chatId);
                    } else {
                        if (!hasEnabled) {
                            return Future.succeededFuture();
                        }
                        automation.telegramId = this.telegramRecord.id();
                        automation.chatId = chatId;
                        settingAutoRecords.add(automation);
                    }

                    return DataVerticle.settingRepository.createOrUpdate(SettingKey.automation.name(), Json.encode(settingAutoRecords))
                            .onSuccess(r -> vertx.eventBus().publish(EventEnum.AUTO_DOWNLOAD_UPDATE.name(), r.value()));
                })
                .mapEmpty();
    }

    public Future<JsonObject> getDownloadStatistics() {
        return Future.all(DataVerticle.fileRepository.getDownloadStatistics(this.telegramRecord.id()),
                client.execute(new TdApi.GetNetworkStatistics())
        ).map(r -> {
            JsonObject jsonObject = r.resultAt(0);
            TdApi.NetworkStatistics networkStatistics = r.resultAt(1);
            Tuple2<Long, Long> bytes = Arrays.stream(networkStatistics.entries)
                    .filter(e -> e instanceof TdApi.NetworkStatisticsEntryFile)
                    .map(e -> {
                        TdApi.NetworkStatisticsEntryFile entry = (TdApi.NetworkStatisticsEntryFile) e;
                        return Tuple.tuple(entry.sentBytes, entry.receivedBytes);
                    })
                    .reduce((a, b) -> Tuple.tuple(a.v1 + b.v1, a.v2 + b.v2))
                    .orElse(Tuple.tuple(0L, 0L));

            jsonObject.put("networkStatistics", JsonObject.of()
                    .put("sinceDate", networkStatistics.sinceDate)
                    .put("sentBytes", bytes.v1)
                    .put("receivedBytes", bytes.v2)
            );

            jsonObject.put("speedStats", avgSpeed.getSpeedStats());
            return jsonObject;
        });
    }

    public Future<JsonObject> getDownloadStatisticsByPhase(Integer timeRange) {
        // 1: 1 hour, 2: 1 day, 3: 1 week, 4: 1 month
        long endTime = System.currentTimeMillis();
        long startTime = switch (timeRange) {
            case 1 -> DateUtil.offsetHour(DateUtil.date(), -1).getTime();
            case 2 -> DateUtil.offsetDay(DateUtil.date(), -1).getTime();
            case 3 -> DateUtil.offsetWeek(DateUtil.date(), -1).getTime();
            case 4 -> DateUtil.offsetMonth(DateUtil.date(), -1).getTime();
            default -> throw new IllegalStateException("Unexpected value: " + timeRange);
        };

        return Future.all(
                        DataVerticle.statisticRepository.getRangeStatistics(StatisticRecord.Type.speed, this.telegramRecord.id(), startTime, endTime)
                                .map(statisticRecords -> TelegramConverter.convertRangedSpeedStats(statisticRecords, timeRange)),
                        DataVerticle.fileRepository.getCompletedRangeStatistics(this.telegramRecord.id(), startTime, endTime, timeRange)
                )
                .map(r -> new JsonObject()
                        .put("speedStats", r.resultAt(0))
                        .put("completedStats", r.resultAt(1))
                );
    }

    public Future<TdApi.AddedProxy> enableProxy(String proxyName) {
        return enableProxy(proxyName, client);
    }

    private Future<TdApi.AddedProxy> enableProxy(String proxyName, TelegramGateway gateway) {
        if (StrUtil.isBlank(proxyName)) return Future.succeededFuture();
        return DataVerticle.settingRepository.<SettingProxyRecords>getByKey(SettingKey.proxys)
                .map(settingProxyRecords -> Optional.ofNullable(settingProxyRecords)
                        .flatMap(r -> r.getProxy(proxyName))
                        .orElseThrow(() -> VertxException.noStackTrace("Proxy %s not found".formatted(proxyName)))
                )
                .compose(proxy -> this.getTdAddedProxy(proxy, gateway)
                        .map(r -> Tuple.tuple(proxy, r))
                )
                .compose(tuple -> {
                    SettingProxyRecords.Item proxy = tuple.v1;
                    TdApi.AddedProxy tdAddedProxy = tuple.v2;
                    boolean edit = false;
                    if (tdAddedProxy != null) {
                        if (tdAddedProxy.isEnabled) {
                            return Future.succeededFuture(tdAddedProxy);
                        }
                        edit = true;
                    }

                    TdApi.ProxyType proxyType;
                    switch (proxy.type) {
                        case "http" -> proxyType = new TdApi.ProxyTypeHttp(proxy.username, proxy.password, false);
                        case "socks5" -> proxyType = new TdApi.ProxyTypeSocks5(proxy.username, proxy.password);
                        case "mtproto" -> proxyType = new TdApi.ProxyTypeMtproto(proxy.secret);
                        case null, default -> {
                            return Future.failedFuture("Unsupported proxy type: %s".formatted(proxy.type));
                        }
                    }
                    TdApi.Proxy tdProxy = new TdApi.Proxy(proxy.server, proxy.port, proxyType);
                    return edit ? gateway.execute(new TdApi.EditProxy(tdAddedProxy.id, tdProxy, true, proxy.name))
                            : gateway.execute(new TdApi.AddProxy(tdProxy, true, proxy.name));
                })
                .compose( r -> {
                    this.proxyName = proxyName;
                    if (this.telegramRecord != null) {
                        return DataVerticle.telegramRepository.update(this.telegramRecord.withProxy(proxyName))
                                .onSuccess(telegramRecord -> this.telegramRecord = telegramRecord)
                                .map(r);
                    } else {
                        return Future.succeededFuture(r);
                    }
                });
    }

    public Future<TdApi.AddedProxy> toggleProxy(JsonObject jsonObject) {
        String toggleProxyName = jsonObject.getString("proxyName");
        if (Objects.equals(toggleProxyName, this.proxyName)) {
            return Future.succeededFuture();
        }

        if (StrUtil.isBlank(toggleProxyName) && StrUtil.isNotBlank(this.proxyName)) {
            // disable proxy
            return client.execute(new TdApi.DisableProxy())
                    .compose(_ -> {
                        this.proxyName = null;
                        if (this.telegramRecord != null) {
                            return DataVerticle.telegramRepository.update(this.telegramRecord.withProxy(null))
                                    .onSuccess(telegramRecord -> this.telegramRecord = telegramRecord)
                                    .mapEmpty();
                        }
                        return Future.succeededFuture();
                    });
        } else {
            return this.enableProxy(toggleProxyName);
        }
    }

    public Future<TdApi.AddedProxy> getTdAddedProxy(SettingProxyRecords.Item proxy) {
        return getTdAddedProxy(proxy, client);
    }

    private Future<TdApi.AddedProxy> getTdAddedProxy(SettingProxyRecords.Item proxy, TelegramGateway gateway) {
        return gateway.execute(new TdApi.GetProxies())
                .map(proxies -> Stream.of(proxies.proxies)
                        .filter(p -> proxy.equalsTdProxy(p.proxy))
                        .findFirst()
                        .orElse(null));
    }

    public Future<TdApi.Proxy> getEnabledTdProxy() {
        return client.execute(new TdApi.GetProxies())
                .map(proxies -> Stream.of(proxies.proxies)
                        .filter(p -> p.isEnabled)
                        .map(p -> p.proxy)
                        .findFirst()
                        .orElse(null));
    }

    public Future<Double> ping() {
        return this.getEnabledTdProxy()
                .compose(proxy -> client.execute(new TdApi.PingProxy(proxy)))
                .map(r -> r.seconds);
    }

    public Future<String> execute(String method, Object params) {
        String code = RandomUtil.randomString(10);
        log.trace("[%s] Execute code: %s method: %s, params: %s".formatted(getRootId(), code, method, params));
        return Future.future(promise -> {
            TdApi.Function<?> func = TdApiHelp.getFunction(method, params);
            if (func == null) {
                promise.fail("Unsupported method: " + method);
                return;
            }
            client.send(func, object -> {
                log.debug("[%s] Execute: [%s] Receive result: %s".formatted(getRootId(), code, object));
                handleDefaultResult(object, code);
            });
            promise.complete(code);
        });
    }

    private void sendEvent(EventPayload payload) {
        vertx.eventBus().publish(EventEnum.TELEGRAM_EVENT.address(),
                JsonObject.of("telegramId", this.getId(), "payload", JsonObject.mapFrom(payload)));
    }

    private void sendFileStatusHttpEvent(TdApi.File file, JsonObject fileUpdated) {
        if (fileUpdated == null || fileUpdated.isEmpty()) return;

        JsonObject statusData = new JsonObject()
                .put("fileId", file.id)
                .put("uniqueId", file.remote.uniqueId)
                .put("downloadStatus", fileUpdated.getString("downloadStatus"))
                .put("localPath", fileUpdated.getString("localPath"))
                .put("completionDate", fileUpdated.getLong("completionDate"))
                .put("downloadedSize", file.local.downloadedSize);

        // 如果文件下载完成，尝试获取并包含缩略图文件信息
        if ("completed".equals(fileUpdated.getString("downloadStatus"))) {
            DataVerticle.fileRepository.getByUniqueId(file.remote.uniqueId)
                    .compose(mainFileRecord -> {
                        if (mainFileRecord != null) {
                            statusData.put("type", mainFileRecord.type());
                        }
                        if (mainFileRecord != null && mainFileRecord.thumbnailUniqueId() != null) {
                            return FileRecordRetriever.getThumbnails(List.of(mainFileRecord))
                                    .map(thumbnailMap -> {
                                        FileRecord thumbnailRecord = thumbnailMap.get(mainFileRecord.thumbnailUniqueId());
                                        if (thumbnailRecord != null && thumbnailRecord.isDownloadStatus(FileRecord.DownloadStatus.completed)) {
                                            statusData.put("thumbnailFile", JsonObject.of(
                                                    "uniqueId", thumbnailRecord.uniqueId(),
                                                    "mimeType", thumbnailRecord.mimeType(),
                                                    "extra", StrUtil.isBlank(thumbnailRecord.extra()) ? null : Json.decodeValue(thumbnailRecord.extra())
                                            ));
                                        }
                                        return statusData;
                                    });
                        }
                        return Future.succeededFuture(statusData);
                    })
                    .onSuccess(finalStatusData -> sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, finalStatusData)))
                    .onFailure(err -> {
                        // 如果获取缩略图失败，仍然发送基本状态信息
                        log.error("Failed to get thumbnail info for file: %s, error: %s".formatted(file.remote.uniqueId, err.getMessage()));
                        sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, statusData));
                    });
        } else {
            // 非完成状态直接发送
            sendEvent(EventPayload.build(EventPayload.TYPE_FILE_STATUS, statusData));
        }
    }

    private void handleAuthorizationResult(TdApi.Object object) {
        switch (object.getConstructor()) {
            case TdApi.Error.CONSTRUCTOR:
                sendEvent(EventPayload.build(EventPayload.TYPE_ERROR, object));
                break;
            case TdApi.Ok.CONSTRUCTOR:
                break;
            default:
                log.warn("[%s] Receive UpdateAuthorizationState with invalid authorization state%s".formatted(getRootId(), object));
        }
    }

    private void handleDefaultResult(TdApi.Object object, String code) {
        if (object.getConstructor() == TdApi.Error.CONSTRUCTOR) {
            sendEvent(EventPayload.build(EventPayload.TYPE_ERROR, code, object));
        } else {
            sendEvent(EventPayload.build(EventPayload.TYPE_METHOD_RESULT, code, object));
        }
    }

    private void handleException(Throwable e) {
        log.error(e);
    }

    private Future<Void> cleanupOldVerticle(String oldRootPath) {
        if (oldRootPath.equals(this.rootPath)) {
            return Future.succeededFuture();
        }
        Optional<TelegramVerticle> found = TelegramVerticles.getAll().stream()
                .filter(v -> v != this && oldRootPath.equals(v.rootPath))
                .findFirst();
        if (found.isEmpty()) {
            return Future.succeededFuture();
        }
        TelegramVerticle old = found.get();
        log.info("[%s] Replacing stale verticle at path: %s".formatted(getRootId(), oldRootPath));
        String deployId = old.deploymentID();
        if (deployId == null) {
            // Not deployed; just drop it from the registry.
            TelegramVerticles.remove(old);
            return Future.succeededFuture();
        }
        // Undeploy first; only drop it from the registry once undeploy succeeds. A failed undeploy
        // must not leave a still-running verticle that is no longer tracked/manageable.
        return vertx.undeploy(deployId)
                .onSuccess(_ -> TelegramVerticles.remove(old))
                .recover(e -> {
                    log.warn("[%s] Could not undeploy stale verticle, keeping it registered: %s"
                            .formatted(getRootId(), e.getMessage()));
                    return Future.succeededFuture();
                })
                .mapEmpty();
    }

    private void handleSaveAvgSpeed() {
        if (!authorized || telegramRecord == null) return;
        AvgSpeed.SpeedStats speedStats = avgSpeed.getSpeedStats();
        if (speedStats.avgSpeed() == 0
            && speedStats.minSpeed() == 0
            && speedStats.medianSpeed() == 0
            && speedStats.maxSpeed() == 0) {
            return;
        }
        JsonObject data = JsonObject.mapFrom(speedStats);
        data.remove("interval");
        DataVerticle.statisticRepository.create(new StatisticRecord(Convert.toStr(telegramRecord.id()),
                StatisticRecord.Type.speed,
                System.currentTimeMillis(),
                data.encode()));

        // Avoid speed not being updated for a long time
        avgSpeed.update(0, System.currentTimeMillis());
    }

    private Future<Void> initAvgSpeed() {
        return DataVerticle.settingRepository.<Integer>getByKey(SettingKey.avgSpeedInterval)
                .compose(interval -> {
                    if (Objects.equals(interval, avgSpeed.getSpeedStats().interval())) {
                        if (avgSpeedPersistenceTimerId == 0) {
                            avgSpeedPersistenceTimerId = vertx.setPeriodic(interval * 1000, _ -> handleSaveAvgSpeed());
                        }
                        return Future.succeededFuture();
                    }

                    avgSpeed = new AvgSpeed(interval);
                    if (avgSpeedPersistenceTimerId != 0) {
                        vertx.cancelTimer(avgSpeedPersistenceTimerId);
                    }
                    avgSpeedPersistenceTimerId = vertx.setPeriodic(interval * 1000, _ -> handleSaveAvgSpeed());
                    return Future.succeededFuture();
                });
    }

    private Future<Void> initEventConsumer() {
        vertx.eventBus().consumer(EventEnum.SETTING_UPDATE.address(SettingKey.avgSpeedInterval.name()), message -> {
            log.debug("Avg Speed Interval update: %s".formatted(message.body()));
            this.initAvgSpeed();
        });
        vertx.eventBus().consumer(EventEnum.SETTING_UPDATE.address(SettingKey.tdlibIdleTimeoutMinutes.name()), message -> {
            idleTimeoutMinutes = Math.max(0, Convert.toInt(message.body(), 0));
            refreshIdlePolicy();
        });

        return Future.succeededFuture();
    }

    private Future<Void> initIdleSleep() {
        return DataVerticle.settingRepository.<Integer>getByKey(SettingKey.tdlibIdleTimeoutMinutes)
                .onSuccess(value -> {
                    idleTimeoutMinutes = Math.max(0, value == null ? 0 : value);
                    refreshIdlePolicy();
                })
                .mapEmpty();
    }

    private void onRequestStarted() {
        synchronized (lifecycleLock) {
            activeRequests++;
            cancelIdleSleepTimerLocked();
        }
    }

    private void onRequestFinished() {
        synchronized (lifecycleLock) {
            if (activeRequests > 0) activeRequests--;
        }
        scheduleIdleSleep();
    }

    private boolean hasSleepBlockingAutomationEnabled() {
        if (telegramRecord == null) return false;
        return AutomationsHolder.INSTANCE.autoRecords().automations.stream()
                .anyMatch(auto -> auto.telegramId == telegramRecord.id()
                                  && ((auto.download != null && auto.download.enabled)
                                      || (auto.preload != null && auto.preload.enabled)));
    }

    private boolean canIdleSleepLocked() {
        return idleTimeoutMinutes > 0
               && clientLifecycle == ClientLifecycle.ACTIVE
               && frontendSessions.isEmpty()
               && activeRequests == 0
               && !downloadsActive
               && !hasSleepBlockingAutomationEnabled();
    }

    private void scheduleIdleSleep() {
        synchronized (lifecycleLock) {
            cancelIdleSleepTimerLocked();
            if (!canIdleSleepLocked() || vertx == null) return;
            idleSleepTimerId = vertx.setTimer(idleTimeoutMinutes * 60_000L, _ -> closeForIdle());
        }
    }

    private void closeForIdle() {
        synchronized (lifecycleLock) {
            idleSleepTimerId = 0;
            if (!canIdleSleepLocked()) return;
            idleClose = true;
            permanentClose = false;
            wakeAfterClose = false;
            clientLifecycle = ClientLifecycle.STOPPING;
            closePromise = Promise.promise();
            readyPromise = Promise.promise();
        }
        log.info("[%s] Closing idle TDLib client".formatted(getRootId()));
        tdlibClient.execute(new TdApi.Close()).onFailure(this::handleCloseFailure);
    }

    private void handleCloseFailure(Throwable failure) {
        Promise<Void> pendingClose;
        synchronized (lifecycleLock) {
            clientLifecycle = ClientLifecycle.ACTIVE;
            idleClose = false;
            permanentClose = false;
            pendingClose = closePromise;
            closePromise = null;
            if (!readyPromise.future().isComplete()) readyPromise.complete();
        }
        if (pendingClose != null && !pendingClose.future().isComplete()) pendingClose.fail(failure);
        log.error("[%s] Failed to close Telegram account: %s".formatted(getRootId(), failure.getMessage()));
        scheduleIdleSleep();
    }

    private boolean isSleepingOrWaking() {
        synchronized (lifecycleLock) {
            return telegramRecord != null
                   && (clientLifecycle == ClientLifecycle.SLEEPING
                       || (clientLifecycle == ClientLifecycle.STARTING && !permanentClose)
                       || (clientLifecycle == ClientLifecycle.STOPPING && idleClose));
        }
    }

    private void cancelIdleSleepTimer() {
        synchronized (lifecycleLock) {
            cancelIdleSleepTimerLocked();
        }
    }

    private void cancelIdleSleepTimerLocked() {
        if (idleSleepTimerId != 0 && vertx != null) {
            vertx.cancelTimer(idleSleepTimerId);
            idleSleepTimerId = 0;
        }
    }

    private Future<Void> initDownloadStatusReconciliation() {
        // Set up periodic timer to reconcile download statuses every 30 seconds
        if (downloadStatusReconciliationTimerId == 0) {
            downloadStatusReconciliationTimerId = vertx.setPeriodic(30000, _ -> reconcileDownloadStatuses());
            log.debug("[%s] Download status reconciliation timer initialized".formatted(getRootId()));
        }
        return Future.succeededFuture();
    }

    Future<Void> reconcileDownloadStatuses() {
        if (!authorized || telegramRecord == null) {
            return Future.succeededFuture();
        }

        log.trace("[%s] Starting download status reconciliation".formatted(getRootId()));

        return DataVerticle.fileRepository.getByDownloadStatus(telegramRecord.id(), FileRecord.DownloadStatus.downloading)
                .compose(fileRecords -> {
                    downloadProgress.keySet().retainAll(fileRecords.stream().map(FileRecord::uniqueId).toList());
                    AtomicBoolean restartAvailable = new AtomicBoolean(true);
                    return Future.all(fileRecords.stream()
                            .map(fileRecord -> reconcileDownload(fileRecord, restartAvailable))
                            .toList()).<Void>mapEmpty();
                })
                .onFailure(e -> log.error(e, "[%s] Failed to reconcile download statuses".formatted(getRootId())));
    }

    private Future<Void> reconcileDownload(FileRecord record, AtomicBoolean restartAvailable) {
        return findDownloadFile(record)
                .recover(e -> {
                    log.debug("[%s] Could not verify download %s: %s"
                            .formatted(getRootId(), record.uniqueId(), e.getMessage()));
                    return Future.succeededFuture();
                })
                .compose(file -> {
                    if (!authorized || !matchesDownload(record, file) || file.local == null) {
                        return Future.succeededFuture();
                    }
                    boolean completed = file.local.isDownloadingCompleted;
                    if (!completed && file.local.isDownloadingActive) {
                        DownloadProgress progress = trackDownloadProgress(record, file);
                        if (!isConnected() || progress.idlePasses() < STALLED_DOWNLOAD_PASSES) {
                            return Future.succeededFuture();
                        }
                        if (progress.restarts() < MAX_DOWNLOAD_RESTARTS) {
                            return restartAvailable.getAndSet(false)
                                    ? restartDownload(record, file, progress)
                                    : Future.succeededFuture();
                        }
                        log.warn("[%s] Download is still stalled after %d restarts: %s"
                                .formatted(getRootId(), progress.restarts(), record.uniqueId()));
                        return releaseDownload(record, file, FileRecord.DownloadStatus.idle);
                    }

                    return (completed
                            ? updateReconciledStatus(record, file, FileRecord.DownloadStatus.completed, file.local.path, System.currentTimeMillis())
                            : updateReconciledStatus(record, file, FileRecord.DownloadStatus.idle, null, null)).mapEmpty();
                });
    }

    private Future<Boolean> updateReconciledStatus(FileRecord record, TdApi.File file, FileRecord.DownloadStatus status,
                                                   String path, Long completionDate) {
        return DataVerticle.fileRepository.reconcileDownloadStatus(record, file.id, status, path, completionDate)
                .onSuccess(updated -> {
                    if (updated) {
                        sendFileStatusHttpEvent(file, JsonObject.of("downloadStatus", status.name(),
                                "localPath", path, "completionDate", completionDate));
                    }
                });
    }

    private DownloadProgress trackDownloadProgress(FileRecord record, TdApi.File file) {
        return downloadProgress.compute(record.uniqueId(), (_, progress) -> {
            if (progress == null || progress.downloadedSize() != file.local.downloadedSize) {
                return new DownloadProgress(file.local.downloadedSize, 0, 0);
            }
            return isConnected()
                    ? new DownloadProgress(progress.downloadedSize(), progress.idlePasses() + 1, progress.restarts())
                    : progress;
        });
    }

    private Future<Void> restartDownload(FileRecord record, TdApi.File file, DownloadProgress attempt) {
        if (downloadRecoveries.putIfAbsent(record.uniqueId(), attempt) != null) {
            return Future.succeededFuture();
        }
        return client.execute(new TdApi.GetMessage(record.chatId(), record.messageId()))
                .transform(message -> client.execute(new TdApi.GetFile(file.id))
                        .compose(currentFile -> {
                            if (!downloadRecoveries.remove(record.uniqueId(), attempt)
                                || !isStillStalled(record, currentFile, attempt)) {
                                return Future.succeededFuture();
                            }
                            if (message.cause() instanceof TelegramRunException e && e.getError().code == 404) {
                                log.warn("[%s] Message of stalled download was deleted: %s"
                                        .formatted(getRootId(), record.uniqueId()));
                                return releaseDownload(record, currentFile, FileRecord.DownloadStatus.error);
                            }
                            downloadProgress.put(record.uniqueId(),
                                    new DownloadProgress(attempt.downloadedSize(), 0, attempt.restarts() + 1));
                            if (message.failed()) {
                                return Future.failedFuture(message.cause());
                            }
                            log.info("[%s] Restart stalled download: %s".formatted(getRootId(), record.uniqueId()));
                            return client.execute(new TdApi.AddFileToDownloads(file.id, record.chatId(), record.messageId(), 32))
                                    .<Void>mapEmpty();
                        }))
                .recover(e -> {
                    log.warn("[%s] Failed to restart stalled download %s: %s"
                            .formatted(getRootId(), record.uniqueId(), e.getMessage()));
                    return Future.succeededFuture();
                })
                .onComplete(_ -> downloadRecoveries.remove(record.uniqueId(), attempt));
    }

    private boolean isStillStalled(FileRecord record, TdApi.File file, DownloadProgress attempt) {
        return authorized
               && isConnected()
               && matchesDownload(record, file)
               && file.local != null
               && file.local.isDownloadingActive
               && !file.local.isDownloadingCompleted
               && file.local.downloadedSize == attempt.downloadedSize();
    }

    private boolean isConnected() {
        return lastConnectionState instanceof TdApi.ConnectionStateReady;
    }

    private Future<Void> releaseDownload(FileRecord record, TdApi.File file, FileRecord.DownloadStatus status) {
        DownloadRelease release = new DownloadRelease();
        if (downloadReleases.putIfAbsent(record.uniqueId(), release) != null) {
            return Future.succeededFuture();
        }
        return client.execute(new TdApi.RemoveFileFromDownloads(file.id, false))
                .compose(_ -> release.startUpdate()
                                ? updateReconciledStatus(record, file, status, null, null).<Void>mapEmpty()
                                : Future.<Void>succeededFuture(),
                        e -> {
                            downloadReleases.remove(record.uniqueId(), release);
                            log.warn("[%s] Failed to remove stalled download %s: %s"
                                    .formatted(getRootId(), record.uniqueId(), e.getMessage()));
                            return Future.succeededFuture();
                        })
                .onComplete(_ -> release.settle());
    }

    private Future<Void> forgetDownload(String uniqueId) {
        downloadProgress.remove(uniqueId);
        downloadRecoveries.remove(uniqueId);
        return supersedeRelease(uniqueId);
    }

    private Future<Void> supersedeRelease(String uniqueId) {
        DownloadRelease release = downloadReleases.remove(uniqueId);
        return release == null ? Future.succeededFuture() : release.supersede();
    }

    private Future<TdApi.File> findDownloadFile(FileRecord record) {
        return client.execute(new TdApi.GetFile(record.id()))
                .recover(_ -> Future.succeededFuture())
                .compose(file -> {
                    if (matchesDownload(record, file)) {
                        return Future.succeededFuture(file);
                    }
                    // A persisted TDLib file ID can be stale after restarting the client.
                    return client.execute(new TdApi.GetMessage(record.chatId(), record.messageId()))
                            .compose(message -> {
                                Integer fileId = TdApiHelp.getFileId(message);
                                if (fileId == null || !record.uniqueId().equals(TdApiHelp.getFileUniqueId(message))) {
                                    return Future.succeededFuture();
                                }
                                return client.execute(new TdApi.GetFile(fileId));
                            });
                });
    }

    private static boolean matchesDownload(FileRecord record, TdApi.File file) {
        return file != null && file.remote != null && record.uniqueId().equals(file.remote.uniqueId);
    }

    private void onConnectionStateUpdated(TdApi.ConnectionState connectionState) {
        this.lastConnectionState = connectionState;
        log.debug("[%s] Connection state: %s".formatted(getRootId(), connectionState.getClass().getSimpleName()));
        if (connectionState.getConstructor() == TdApi.ConnectionStateWaitingForNetwork.CONSTRUCTOR) {
            // Tell TDLib the network is available so it retries connecting instead of waiting indefinitely.
            tdlibClient.execute(new TdApi.SetNetworkType(new TdApi.NetworkTypeOther()), true);
        }
        sendEvent(EventPayload.build(EventPayload.TYPE_CONNECTION, new JsonObject()
                .put("state", connectionStateName(connectionState))));
    }

    private static String connectionStateName(TdApi.ConnectionState state) {
        return switch (state.getConstructor()) {
            case TdApi.ConnectionStateReady.CONSTRUCTOR -> "ready";
            case TdApi.ConnectionStateConnecting.CONSTRUCTOR -> "connecting";
            case TdApi.ConnectionStateConnectingToProxy.CONSTRUCTOR -> "connectingToProxy";
            case TdApi.ConnectionStateUpdating.CONSTRUCTOR -> "updating";
            case TdApi.ConnectionStateWaitingForNetwork.CONSTRUCTOR -> "waitingForNetwork";
            default -> "unknown";
        };
    }

    private void onAuthorizationStateUpdated(TdApi.AuthorizationState authorizationState) {
        log.debug("[%s] Receive authorization state update: %s"
                .formatted(getRootId(), authorizationState.getClass().getSimpleName()));
        this.lastAuthorizationState = authorizationState;
        switch (authorizationState.getConstructor()) {
            case TdApi.AuthorizationStateWaitTdlibParameters.CONSTRUCTOR:
                TdApi.SetTdlibParameters request = new TdApi.SetTdlibParameters();
                request.databaseDirectory = this.rootPath;
                request.useMessageDatabase = true;
                request.useFileDatabase = true;
                request.useChatInfoDatabase = true;
                request.useSecretChats = true;
                request.apiId = Config.TELEGRAM_API_ID;
                request.apiHash = Config.TELEGRAM_API_HASH;
                request.systemLanguageCode = "en";
                request.deviceModel = "Telegram Files";
                request.applicationVersion = Start.VERSION;
                log.trace("[%s] Send SetTdlibParameters: %s".formatted(getRootId(), request));

                tdlibClient.execute(request).onSuccess(this::handleAuthorizationResult);
                break;
            case TdApi.AuthorizationStateWaitPhoneNumber.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitOtherDeviceConfirmation.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitEmailAddress.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitEmailCode.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitCode.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitRegistration.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitPassword.CONSTRUCTOR:
            case TdApi.AuthorizationStateWaitPremiumPurchase.CONSTRUCTOR:
                authorized = false;
                sendEvent(EventPayload.build(EventPayload.TYPE_AUTHORIZATION, authorizationState));
                break;
            case TdApi.AuthorizationStateReady.CONSTRUCTOR:
                authorized = true;
                boolean becameActive;
                synchronized (lifecycleLock) {
                    becameActive = clientLifecycle != ClientLifecycle.STOPPING;
                    if (becameActive) {
                        clientLifecycle = ClientLifecycle.ACTIVE;
                        idleClose = false;
                        permanentClose = false;
                        if (!readyPromise.future().isComplete()) readyPromise.complete();
                    }
                }
                if (!becameActive) {
                    authorized = false;
                    break;
                }
                if (telegramRecord == null) {
                    client.execute(new TdApi.GetMe())
                            .compose(user -> {
                                TelegramRecord record = new TelegramRecord(user.id, user.firstName, this.rootPath, this.proxyName);
                                // Check existence explicitly rather than inferring a duplicate-key from the
                                // exception message (brittle across DB drivers/versions/locales).
                                return DataVerticle.telegramRepository.getById(user.id)
                                        .compose(existing -> {
                                            if (existing == null) {
                                                return DataVerticle.telegramRepository.create(record);
                                            }
                                            // Account already registered (e.g. re-auth into a fresh root):
                                            // take over by cleaning up the stale verticle, then update the record.
                                            return cleanupOldVerticle(existing.rootPath())
                                                    .compose(_ -> DataVerticle.telegramRepository.update(record));
                                        });
                            })
                            .onSuccess(o -> {
                                telegramRecord = o;
                                log.info("[%s] Account <%s> Authorization Ready".formatted(getRootId(), this.telegramRecord.firstName()));
                            })
                            .onFailure(e -> log.error("[%s] Authorization Ready, but failed to create telegram record: %s".formatted(getRootId(), e.getMessage())));
                } else {
                    log.info("[%s] Account <%s> Authorization Ready".formatted(getRootId(), this.telegramRecord.firstName()));
                }
                sendEvent(EventPayload.build(EventPayload.TYPE_AUTHORIZATION, authorizationState));
                telegramChats.loadMainChatList();
                telegramChats.loadArchivedChatList();
                if (becameActive) scheduleIdleSleep();
                break;
            case TdApi.AuthorizationStateLoggingOut.CONSTRUCTOR:
                authorized = false;
                sendEvent(EventPayload.build(EventPayload.TYPE_AUTHORIZATION, authorizationState));
                break;
            case TdApi.AuthorizationStateClosing.CONSTRUCTOR:
                authorized = false;
                break;
            case TdApi.AuthorizationStateClosed.CONSTRUCTOR:
                authorized = false;
                Promise<Void> completedClose;
                boolean restart;
                synchronized (lifecycleLock) {
                    restart = idleClose && wakeAfterClose && !permanentClose;
                    clientLifecycle = idleClose ? ClientLifecycle.SLEEPING : ClientLifecycle.CLOSED;
                    completedClose = closePromise;
                    closePromise = null;
                    idleClose = false;
                    wakeAfterClose = false;
                }
                if (completedClose != null && !completedClose.future().isComplete()) completedClose.complete();
                log.info("[%s] Account <%s> closed".formatted(this.getRootId(), this.telegramRecord.firstName()));
                if (needDelete) {
                    deleteAccountData();
                }
                if (restart) {
                    vertx.runOnContext(_ -> initializeTelegramGateway());
                }
                break;
            default:
                log.warn("[%s] Unsupported authorization state received:%s".formatted(this.getRootId(), authorizationState));
        }
    }

    private Future<Void> deleteAccountData() {
        File root = FileUtil.file(this.rootPath);
        if (root.exists()) FileUtil.del(root);
        Future<Void> deletion = getId() instanceof Long telegramId
                ? DataVerticle.telegramRepository.delete(telegramId).mapEmpty()
                : Future.succeededFuture();
        return deletion
                .onSuccess(_ -> log.info("[%s] Telegram account deleted".formatted(this.getRootId())))
                .onFailure(e -> log.error("[%s] Failed to delete telegram record: %s"
                        .formatted(this.getRootId(), e.getMessage())));
    }

    private void onFileUpdated(TdApi.UpdateFile updateFile) {
        log.trace("📃[%s] Receive file update: %s".formatted(getRootId(), updateFile));
        TdApi.File file = updateFile.file;
        if (file != null) {
            String localPath = null;
            Long completionDate = null;
            if (file.local != null && file.local.isDownloadingCompleted) {
                localPath = file.local.path;
                completionDate = System.currentTimeMillis();
            }
            String finalLocalPath = localPath;
            Long finalCompletionDate = completionDate;
            DataVerticle.fileRepository.getByUniqueId(file.remote.uniqueId)
                    .onSuccess(fileRecord -> {
                        FileRecord.DownloadStatus downloadStatus = TdApiHelp.getDownloadStatus(file);

                        if (fileRecord != null && telegramRecord != null) {
                            if (finalCompletionDate == null && downloadReleases.containsKey(fileRecord.uniqueId())) {
                                return;
                            }
                            if (fileRecord.isDownloadStatus(FileRecord.DownloadStatus.completed) &&
                                fileRecord.isTransferStatus(FileRecord.TransferStatus.completed)) {
                                // A downstream consumer may move the transferred file after delivery.
                                return;
                            }
                            if (downloadStatus == null) {
                                // Check if download actually completed even though getDownloadStatus returned null
                                if (file.local != null && file.local.isDownloadingCompleted) {
                                    log.debug("[%s] File download completed but getDownloadStatus returned null: %s".formatted(getRootId(), file.remote.uniqueId));
                                    downloadStatus = FileRecord.DownloadStatus.completed;
                                } else {
                                    downloadStatus = FileRecord.DownloadStatus.idle;
                                }
                            }
                            if (fileRecord.isDownloadStatus(FileRecord.DownloadStatus.error)
                                && downloadStatus == FileRecord.DownloadStatus.idle) {
                                return;
                            }
                            DataVerticle.fileRepository.updateDownloadStatus(telegramRecord.id(), file.id,
                                            file.remote.uniqueId,
                                            finalLocalPath,
                                            downloadStatus,
                                            finalCompletionDate)
                                    .onSuccess(r -> sendFileStatusHttpEvent(file, r));
                        }
                    });

            if (lastFileEventTime == 0 || System.currentTimeMillis() - lastFileEventTime > 1000) {
                sendEvent(EventPayload.build(EventPayload.TYPE_FILE, updateFile));
                lastFileEventTime = System.currentTimeMillis();
            }
        }
    }

    private void onFileDownloadsUpdated(TdApi.UpdateFileDownloads updateFileDownloads) {
        log.trace("[%s] Receive file downloads update: %s".formatted(getRootId(), updateFileDownloads));
        downloadsActive = updateFileDownloads.totalCount > 0
                          && updateFileDownloads.downloadedSize < updateFileDownloads.totalSize;
        if (downloadsActive) cancelIdleSleepTimer();
        else scheduleIdleSleep();
        avgSpeed.update(updateFileDownloads.downloadedSize, System.currentTimeMillis());
        if (lastFileDownloadEventTime == 0 || System.currentTimeMillis() - lastFileDownloadEventTime > 1000) {
            sendEvent(EventPayload.build(EventPayload.TYPE_FILE_DOWNLOAD, updateFileDownloads));
            lastFileDownloadEventTime = System.currentTimeMillis();
        }
    }

    private void onMessageReceived(TdApi.Message message) {
        log.trace("[%s] Receive message: %s".formatted(getRootId(), message));
        if (this.telegramRecord == null) {
            log.trace("[%s] Telegram record is null, can't handle message".formatted(getRootId()));
            return;
        }
        vertx.eventBus().publish(EventEnum.MESSAGE_RECEIVED.address(), JsonObject.of()
                .put("telegramId", telegramRecord.id())
                .put("chatId", message.chatId)
                .put("messageId", message.id)
        );
    }

    private Future<Boolean> updateSource(FileRecord current, FileRecord source) {
        if (current == null) {
            return Future.succeededFuture(false);
        }
        boolean movable = !isSameMessage(current, source)
                          && current.uniqueId().equals(source.uniqueId())
                          && current.isTransferStatus(FileRecord.TransferStatus.idle);
        return (movable
                ? AutomationsHolder.INSTANCE.getTransferAutomation(current).map(Objects::isNull)
                : Future.succeededFuture(false))
                .compose(moved -> moved
                        ? DataVerticle.fileRepository.updateSource(current, source)
                                .compose(updated -> updated ? Future.succeededFuture(true) : updateChangedSource(current, source))
                        : DataVerticle.fileRepository.updateFileId(source.telegramId(), source.id(), source.uniqueId()).map(false));
    }

    private Future<Boolean> updateChangedSource(FileRecord previous, FileRecord source) {
        return DataVerticle.fileRepository.getByUniqueId(source.uniqueId())
                .compose(current -> {
                    boolean changed = current != null
                                      && !(isSameMessage(previous, current)
                                           && Objects.equals(previous.transferStatus(), current.transferStatus()));
                    return changed ? updateSource(current, source) : Future.succeededFuture(false);
                });
    }

    private static boolean isSameMessage(FileRecord first, FileRecord second) {
        return first.telegramId() == second.telegramId()
               && first.chatId() == second.chatId()
               && first.messageId() == second.messageId();
    }

    private FileRecord convertFileRecord(TdApi.Message message, TdApi.MessageThreadInfo messageThreadInfo) {
        return TdApiHelp.getFileHandler(message)
                .orElseThrow(() -> VertxException.noStackTrace("not support message type"))
                .convertFileRecord(telegramRecord.id())
                .withThreadInfo(messageThreadInfo);
    }

    private static Future<JsonObject> completedStatus(String uniqueId) {
        return DataVerticle.fileRepository.getByUniqueId(uniqueId)
                .map(fileRecord -> JsonObject.of("downloadStatus", fileRecord.downloadStatus(),
                        "localPath", fileRecord.localPath(),
                        "completionDate", fileRecord.completionDate()));
    }

    private Future<Void> syncFileDownloadStatus(TdApi.File file, TdApi.Message message, TdApi.MessageThreadInfo messageThreadInfo) {
        return DataVerticle.fileRepository
                .getByUniqueId(file.remote.uniqueId)
                .compose(fileRecord -> {
                    if (fileRecord != null) {
                        if (fileRecord.isDownloadStatus(FileRecord.DownloadStatus.completed)
                            && fileRecord.isTransferStatus(FileRecord.TransferStatus.completed)) {
                            return Future.succeededFuture();
                        }
                        Future<JsonObject> statusUpdated = DataVerticle.fileRepository.updateDownloadStatus(
                                telegramRecord.id(),
                                file.id,
                                file.remote.uniqueId,
                                file.local.path,
                                FileRecord.DownloadStatus.completed,
                                System.currentTimeMillis()
                        );
                        if (message == null) {
                            return statusUpdated;
                        }
                        return statusUpdated.compose(updated -> updateSource(fileRecord, convertFileRecord(message, messageThreadInfo))
                                .compose(moved -> moved ? completedStatus(fileRecord.uniqueId()) : Future.succeededFuture(updated)));
                    }

                    if (message == null) {
                        return Future.failedFuture("File not found");
                    }

                    return DataVerticle.fileRepository.createIfNotExist(convertFileRecord(message, messageThreadInfo))
                            .compose(_ -> DataVerticle.fileRepository.updateDownloadStatus(
                                    telegramRecord.id(),
                                    file.id,
                                    file.remote.uniqueId,
                                    file.local.path,
                                    FileRecord.DownloadStatus.completed,
                                    System.currentTimeMillis()
                            ));
                })
                .compose(r -> {
                    sendFileStatusHttpEvent(file, r);
                    // Reconciliation is idempotent: an empty update means the database already
                    // contains the same completed path and status, not that synchronization failed.
                    return Future.succeededFuture();
                });
    }
}
