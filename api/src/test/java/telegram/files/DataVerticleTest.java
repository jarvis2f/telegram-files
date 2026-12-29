package telegram.files;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.lang.Version;
import cn.hutool.log.Log;
import cn.hutool.log.LogFactory;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import io.vertx.sqlclient.SqlClient;
import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import telegram.files.repository.FileRecord;
import telegram.files.repository.SettingKey;
import telegram.files.repository.TelegramRecord;

import java.util.List;
import java.util.concurrent.CompletionException;

@ExtendWith(VertxExtension.class)
public class DataVerticleTest {

    private static final Log log = LogFactory.get();

    @BeforeAll
    static void setUp() {
        printDBInfo();
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("Writes after a committed transaction survive a restart")
    void writesAfterCommitSurviveRestart(Vertx vertx) {
        MessyUtils.await(DataVerticle.pool.withTransaction(connection -> connection.query("SELECT 1").execute()));

        assertWriteSurvivesRestart(vertx);
    }

    @Test
    @DisplayName("Writes after a rolled back transaction survive a restart")
    void writesAfterRollbackSurviveRestart(Vertx vertx) {
        Future<Void> transaction = DataVerticle.pool.withTransaction(connection -> connection.query("SELECT 1").execute()
                .compose(rows -> Future.failedFuture("rollback")));
        Assertions.assertThrows(CompletionException.class, () -> MessyUtils.await(transaction));

        assertWriteSurvivesRestart(vertx);
    }

    private static void assertWriteSurvivesRestart(Vertx vertx) {
        MessyUtils.await(DataVerticle.settingRepository.createOrUpdate(SettingKey.tags.name(), "saved"));

        vertx.deploymentIDs().forEach(deploymentId -> MessyUtils.await(vertx.undeploy(deploymentId)));
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));

        Assertions.assertEquals(List.of("saved"), MessyUtils.await(DataVerticle.settingRepository.getByKey(SettingKey.tags)));
    }

    public static void printDBInfo() {
        if (Config.isSqlite()) {
            log.debug("DB_PATH: " + DataVerticle.getDataPath());
        } else if (Config.isPostgres() || Config.isMysql()) {
            log.debug("DB_HOST: " + Config.DB_HOST);
            log.debug("DB_PORT: " + Config.DB_PORT);
            log.debug("DB_NAME: " + Config.DB_NAME);
            log.debug("DB_USER: " + Config.DB_USER);
        } else {
            log.error("Unknown database type");
        }
    }

    public static Future<Void> clear(Vertx vertx) {
        if (Config.isSqlite()) {
            String appRoot = Config.APP_ROOT;
            if (FileUtil.file(appRoot).exists()) {
                FileUtil.clean(appRoot);
            }
            return Future.succeededFuture();
        } else if (Config.isPostgres()) {
            SqlClient sqlClient = DataVerticle.createSqlClient(vertx, DataVerticle.createDefaultOptions());

            return sqlClient
                    .query("ALTER DATABASE \"%s\" ALLOW_CONNECTIONS false;".formatted(Config.DB_NAME)).execute()
                    .compose(r -> sqlClient
                            .query("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '%s';".formatted(Config.DB_NAME)).execute()
                    )
                    .compose(r -> sqlClient
                            .query("DROP DATABASE \"%s\";".formatted(Config.DB_NAME)).execute()
                    )
                    .onFailure(t -> log.error("Failed to clear database", t))
                    .onComplete(r -> {
                        if (r.succeeded()) {
                            log.debug("Database cleared");
                        }
                        sqlClient.close();
                    })
                    .mapEmpty();
        } else if (Config.isMysql()) {
            SqlClient sqlClient = DataVerticle.createSqlClient(vertx, DataVerticle.createDefaultOptions());

            return sqlClient
                    .query("DROP SCHEMA IF EXISTS `%s`".formatted(Config.DB_NAME))
                    .execute()
                    .onFailure(t -> log.error("Failed to clear database", t))
                    .onComplete(r -> {
                        if (r.succeeded()) {
                            log.debug("Database cleared");
                        }
                        sqlClient.close();
                    })
                    .mapEmpty();
        } else {
            return Future.failedFuture("Unknown database type");
        }
    }

    @BeforeEach
    @DisplayName("Deploy data verticle")
    void deployVerticle(Vertx vertx, VertxTestContext testContext) {
        vertx.deployVerticle(new DataVerticle())
                .onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("Check table initialization")
    void checkTableInitialization(Vertx vertx, VertxTestContext testContext) {
        DataVerticle.settingRepository.<Version>getByKey(SettingKey.version)
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertNotNull(r);
                    Assertions.assertEquals(new Version(Start.VERSION), r);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Missing thumbnail auto load setting defaults to enabled")
    void missingThumbnailAutoLoadSettingDefaultsToEnabled(Vertx vertx, VertxTestContext testContext) {
        DataVerticle.pool.query("DELETE FROM setting_record WHERE key = 'thumbnailAutoLoad'")
                .execute()
                .compose(_ -> DataVerticle.settingRepository.<Boolean>getByKey(SettingKey.thumbnailAutoLoad))
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertTrue(Boolean.FALSE.equals(r), "Expected thumbnailAutoLoad default false, got " + r);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Disabled thumbnail auto load skips thumbnail preload")
    void disabledThumbnailAutoLoadSkipsThumbnailPreload(Vertx vertx, VertxTestContext testContext) {
        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(_ -> new TdApi.Ok());
        TelegramVerticle telegramVerticle = new TelegramVerticle("/tmp/account-fixture", () -> gateway);
        telegramVerticle.telegramRecord = new TelegramRecord(42, "test", "test", null);

        TdApi.FoundChatMessages foundChatMessages = new TdApi.FoundChatMessages(
                1,
                new TdApi.Message[]{messageWithVideoThumbnail("preload_thumbnail_unique_id", 7)},
                0
        );

        DataVerticle.settingRepository.createOrUpdate(SettingKey.thumbnailAutoLoad.name(), "false")
                .compose(_ -> telegramVerticle.preloadThumbnails(foundChatMessages))
                .compose(_ -> DataVerticle.fileRepository.getByUniqueId("preload_thumbnail_unique_id"))
                .onComplete(testContext.succeeding(storedThumbnail -> testContext.verify(() -> {
                    Assertions.assertNull(storedThumbnail);
                    Assertions.assertTrue(gateway.requests().isEmpty());
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Disabled thumbnail auto load does not block explicit thumbnail download")
    void disabledThumbnailAutoLoadDoesNotBlockExplicitThumbnailDownload(Vertx vertx, VertxTestContext testContext) {
        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(_ -> new TdApi.Ok());
        TelegramVerticle telegramVerticle = new TelegramVerticle("/tmp/account-fixture", () -> gateway);
        telegramVerticle.telegramRecord = new TelegramRecord(42, "test", "test", null);
        telegramVerticle.client = gateway;

        FileRecord thumbnailRecord = new FileRecord(
                7, "thumbnail_unique_id", 42, 100, 200, 0, 1, false, 1024, 0,
                "thumbnail", "image/jpeg", "thumbnail.jpg", null, null, "", "{\"width\":120,\"height\":90}",
                null, FileRecord.DownloadStatus.idle.name(), FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
        );

        DataVerticle.settingRepository.createOrUpdate(SettingKey.thumbnailAutoLoad.name(), "false")
                .compose(_ -> telegramVerticle.downloadThumbnail(100L, 200L, thumbnailRecord))
                .onComplete(testContext.succeeding(downloadStarted -> testContext.verify(() -> {
                    Assertions.assertTrue(downloadStarted);
                    Assertions.assertEquals(1, gateway.requests().size());
                    Assertions.assertInstanceOf(TdApi.AddFileToDownloads.class, gateway.requests().getFirst());
                    testContext.completeNow();
                })));
    }

    private static TdApi.Message messageWithVideoThumbnail(String thumbnailUniqueId, int thumbnailFileId) {
        TdApi.Message message = new TdApi.Message();
        message.id = 200;
        message.chatId = 100;
        message.date = 1;

        TdApi.LocalFile localFile = new TdApi.LocalFile("", true, true, false, false, 0, 0, 0);
        TdApi.RemoteFile remoteFile = new TdApi.RemoteFile("remote-thumbnail", thumbnailUniqueId, false, true, 0);
        TdApi.File thumbnailFile = new TdApi.File(thumbnailFileId, 1024, 1024, localFile, remoteFile);
        TdApi.Thumbnail thumbnail = new TdApi.Thumbnail(new TdApi.ThumbnailFormatJpeg(), 120, 90, thumbnailFile);

        TdApi.RemoteFile videoRemoteFile = new TdApi.RemoteFile("remote-video", "video_unique_id", false, true, 0);
        TdApi.File videoFile = new TdApi.File(8, 4096, 4096, localFile, videoRemoteFile);
        TdApi.Video video = new TdApi.Video();
        video.thumbnail = thumbnail;
        video.video = videoFile;
        video.mimeType = "video/mp4";

        TdApi.MessageVideo content = new TdApi.MessageVideo();
        content.video = video;
        content.caption = new TdApi.FormattedText();
        message.content = content;

        return message;
    }

    @Test
    @DisplayName("Test Create telegram record")
    void createTelegramRecordTest(Vertx vertx, VertxTestContext testContext) {
        TelegramRecord telegramRecord = new TelegramRecord(1, "test", "test", null);
        DataVerticle.telegramRepository.create(telegramRecord)
                .compose(r -> DataVerticle.telegramRepository.getById(r.id()))
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertEquals(telegramRecord, r);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test Get all telegram record")
    void getAllTelegramRecordTest(Vertx vertx, VertxTestContext testContext) {
        TelegramRecord telegramRecord = new TelegramRecord(1, "test", "test", null);
        TelegramRecord telegramRecord2 = new TelegramRecord(2, "test2", "test2", null);
        DataVerticle.telegramRepository.create(telegramRecord)
                .compose(r -> DataVerticle.telegramRepository.create(telegramRecord2))
                .compose(r -> DataVerticle.telegramRepository.getAll())
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertEquals(2, r.size());
                    Assertions.assertEquals(telegramRecord, r.get(0));
                    Assertions.assertEquals(telegramRecord2, r.get(1));
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test Get file record by primary key")
    void getFileRecordByPrimaryKeyTest(Vertx vertx, VertxTestContext testContext) {
        FileRecord fileRecord = new FileRecord(
                1, "unique_id", 1, 1, 1, 1, 1, false, 1, 0, "type", "mime_type", "file_name", "thumbnail", "thumbnailUniqueId", "caption", "extra", "local_path", "download_status", "transfer_status", 0, null, null, 0, 0, 0
        );
        DataVerticle.fileRepository.create(fileRecord)
                .compose(r -> DataVerticle.fileRepository.getByPrimaryKey(r.id(), r.uniqueId()))
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertEquals(fileRecord, r);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test update file download status")
    void updateFileDownloadStatusTest(Vertx vertx, VertxTestContext testContext) {
        FileRecord fileRecord = new FileRecord(
                1, "unique_id", 1, 1, 1, 1, 1, false, 1, 0, "type", "mime_type", "file_name", "thumbnail", "thumbnailUniqueId", "caption", "extra", null, FileRecord.DownloadStatus.idle.name(), FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
        );
        String updateLocalPath = "local_path";
        Long completionDate = 1L;
        int newFileId = 2;
        DataVerticle.fileRepository.create(fileRecord)
                .compose(r -> DataVerticle.fileRepository.updateDownloadStatus(r.telegramId(), newFileId, r.uniqueId(), updateLocalPath, FileRecord.DownloadStatus.downloading, completionDate))
                .compose(r -> {
                    testContext.verify(() -> {
                        Assertions.assertEquals(updateLocalPath, r.getString("localPath"));
                        Assertions.assertEquals(FileRecord.DownloadStatus.downloading.name(), r.getString("downloadStatus"));
                        Assertions.assertEquals(completionDate, r.getLong("completionDate"));
                    });
                    return DataVerticle.fileRepository.getByPrimaryKey(newFileId, fileRecord.uniqueId());
                })
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertEquals(newFileId, r.id());
                    Assertions.assertEquals(FileRecord.DownloadStatus.downloading.name(), r.downloadStatus());
                    Assertions.assertEquals(updateLocalPath, r.localPath());
                    testContext.completeNow();
                })));
    }

    @Test
    void reconcilesInterruptedDownloadsWithoutReleasingActiveOrUnverifiedFiles(Vertx vertx) {
        var repository = DataVerticle.fileRepository;
        var downloading = FileRecord.DownloadStatus.downloading;
        var idle = FileRecord.DownloadStatus.idle;
        for (int id : List.of(101, 102, 103, 104, 105)) {
            MessyUtils.await(repository.create(new FileRecord(
                    id, "file-" + id, 42, 1, id, 0, 1, false, 1, 0, "file", null,
                    "file.txt", null, null, null, null, null, downloading.name(),
                    FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0)));
        }
        var unavailable = MessyUtils.await(repository.getByUniqueId("file-105"));
        var currentFile = downloadFile(204, "file-104", false, false);
        var document = new TdApi.Document();
        document.document = currentFile;
        var message = new TdApi.Message();
        var content = new TdApi.MessageDocument();
        content.document = document;
        message.content = content;

        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(request -> switch (request) {
            case TdApi.GetFile file -> switch (file.fileId) {
                case 101 -> downloadFile(101, "file-101", false, false);
                case 102 -> downloadFile(102, "file-102", true, false);
                case 103 -> downloadFile(103, "file-103", false, true);
                case 204 -> currentFile;
                default -> new TdApi.Error(400, "File ID unavailable");
            };
            case TdApi.GetMessage getMessage when getMessage.messageId == 104 -> message;
            default -> new TdApi.Error(404, "Unavailable");
        });
        var telegram = new TelegramVerticle(new TelegramRecord(42, "test", "/tmp/account-42", null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.client = gateway;
        telegram.authorized = true;

        MessyUtils.await(telegram.reconcileDownloadStatuses());

        Assertions.assertEquals(2, MessyUtils.await(repository.countByStatus(42, downloading)));
        Assertions.assertTrue(MessyUtils.await(repository.getByUniqueId("file-101")).isDownloadStatus(idle));
        Assertions.assertTrue(MessyUtils.await(repository.getByUniqueId("file-102")).isDownloadStatus(downloading));
        var completed = MessyUtils.await(repository.getByUniqueId("file-103"));
        Assertions.assertTrue(completed.isDownloadStatus(FileRecord.DownloadStatus.completed));
        Assertions.assertEquals("/tmp/downloaded.txt", completed.localPath());
        var replaced = MessyUtils.await(repository.getByUniqueId("file-104"));
        Assertions.assertEquals(204, replaced.id());
        Assertions.assertTrue(replaced.isDownloadStatus(idle));
        Assertions.assertTrue(MessyUtils.await(repository.getByUniqueId("file-105")).isDownloadStatus(downloading));

        var paused = FileRecord.DownloadStatus.paused;
        MessyUtils.await(repository.updateDownloadStatus(unavailable.telegramId(), 105, unavailable.uniqueId(), null, paused, null));
        Assertions.assertFalse(MessyUtils.await(repository.reconcileDownloadStatus(unavailable, 105, idle, null, null)));
        Assertions.assertTrue(MessyUtils.await(repository.getByUniqueId("file-105")).isDownloadStatus(paused));
    }

    private static TdApi.File downloadFile(int id, String uniqueId, boolean active, boolean completed) {
        var local = new TdApi.LocalFile();
        local.path = completed ? "/tmp/downloaded.txt" : "";
        local.isDownloadingActive = active;
        local.isDownloadingCompleted = completed;
        var remote = new TdApi.RemoteFile();
        remote.uniqueId = uniqueId;
        return new TdApi.File(id, 1, 1, local, remote);
    }

    @Test
    @DisplayName("Test update file transfer status")
    void updateFileTransferStatusTest(Vertx vertx, VertxTestContext testContext) {
        FileRecord fileRecord = new FileRecord(
                1, "unique_id", 1, 1, 1, 1, 1, false, 1, 0, "type", "mime_type", "file_name", "thumbnail", "thumbnailUniqueId", "caption", "extra", null, FileRecord.DownloadStatus.idle.name(), FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
        );
        String updateLocalPath = "local_path";
        DataVerticle.fileRepository.create(fileRecord)
                .compose(r -> DataVerticle.fileRepository.updateTransferStatus(r.uniqueId(), FileRecord.TransferStatus.completed, updateLocalPath))
                .compose(r -> {
                    testContext.verify(() -> {
                        Assertions.assertEquals(updateLocalPath, r.getString("localPath"));
                        Assertions.assertEquals(FileRecord.TransferStatus.completed.name(), r.getString("transferStatus"));
                    });
                    return DataVerticle.fileRepository.getByUniqueId(fileRecord.uniqueId());
                })
                .onComplete(testContext.succeeding(r -> testContext.verify(() -> {
                    Assertions.assertEquals(FileRecord.TransferStatus.completed.name(), r.transferStatus());
                    Assertions.assertEquals(updateLocalPath, r.localPath());
                    testContext.completeNow();
                })));
    }

}
