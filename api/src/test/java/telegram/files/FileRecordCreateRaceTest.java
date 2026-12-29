package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import io.vertx.sqlclient.Row;
import org.drinkless.tdlib.TdApi;
import org.jooq.lambda.tuple.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import telegram.files.repository.FileRecord;
import telegram.files.repository.TelegramRecord;
import telegram.files.repository.impl.FileRepositoryImpl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(VertxExtension.class)
public class FileRecordCreateRaceTest {

    private static final FileRecord FILE_RECORD = new FileRecord(
            1, "race_unique_id", 1, 1, 1, 7, 1, false, 1, 0, "photo", "image/jpeg", "file_name", null, null, "caption", null, null,
            FileRecord.DownloadStatus.idle.name(), FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
    );

    private FileRepositoryImpl fileRepository;

    @BeforeEach
    void deployVerticle(Vertx vertx, VertxTestContext testContext) {
        vertx.deployVerticle(new DataVerticle())
                .onSuccess(_ -> fileRepository = spy(new FileRepositoryImpl(DataVerticle.pool)))
                .onComplete(testContext.succeedingThenComplete());
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        DataVerticleTest.clear(vertx).onComplete(testContext.succeedingThenComplete());
    }

    @Test
    @DisplayName("Album update failure after a successful insert is propagated")
    void albumUpdateFailureAfterInsertIsPropagated(VertxTestContext testContext) {
        RuntimeException albumFailure = new RuntimeException("album update failed");
        doReturn(Future.failedFuture(albumFailure))
                .when(fileRepository).updateAlbumDataByMediaAlbumId(anyLong(), any(), anyLong());

        fileRepository.createIfNotExist(FILE_RECORD)
                .onComplete(testContext.failing(err -> fileRepository.getByUniqueId(FILE_RECORD.uniqueId())
                        .onComplete(testContext.succeeding(stored -> testContext.verify(() -> {
                            Assertions.assertSame(albumFailure, err);
                            Assertions.assertNotNull(stored);
                            testContext.completeNow();
                        })))));
    }

    @Test
    @DisplayName("Losing the insert race reports the record as existing")
    void losingTheInsertRaceReturnsFalse(VertxTestContext testContext) {
        fileRepository.create(FILE_RECORD)
                .compose(_ -> {
                    doReturn(Future.succeededFuture(null))
                            .doCallRealMethod()
                            .when(fileRepository).getByUniqueId(FILE_RECORD.uniqueId());
                    return fileRepository.createIfNotExist(FILE_RECORD);
                })
                .onComplete(testContext.succeeding(created -> testContext.verify(() -> {
                    Assertions.assertFalse(created);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Two accounts recording the same file at the same time create one record")
    void twoAccountsCreateOneRecord(VertxTestContext testContext) {
        FileRecord secondAccountRecord = new FileRecord(
                2, FILE_RECORD.uniqueId(), 2, 1, 1, 7, 1, false, 1, 0, "photo", "image/jpeg", "file_name", null, null, "caption", null, null,
                FileRecord.DownloadStatus.idle.name(), FileRecord.TransferStatus.idle.name(), 0, null, null, 0, 0, 0
        );

        Future.all(fileRepository.createIfNotExist(FILE_RECORD), fileRepository.createIfNotExist(secondAccountRecord))
                .compose(created -> DataVerticle.pool.query("SELECT id FROM file_record").execute()
                        .map(rows -> Tuple.tuple(created, rows.size())))
                .onComplete(testContext.succeeding(results -> testContext.verify(() -> {
                    Assertions.assertNotEquals(results.v1.<Boolean>resultAt(0), results.v1.<Boolean>resultAt(1));
                    Assertions.assertEquals(1, results.v2);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Registering a downloaded file that another account has just recorded updates that record and keeps its file id")
    void downloadedFileRecordedByAnotherAccountIsUpdated(Vertx vertx, VertxTestContext testContext) {
        DataVerticle.fileRepository = fileRepository;

        fileRepository.create(FILE_RECORD)
                .compose(_ -> {
                    doReturn(Future.succeededFuture(null))
                            .doReturn(Future.succeededFuture(null))
                            .doCallRealMethod()
                            .when(fileRepository).getByUniqueId(FILE_RECORD.uniqueId());
                    return registerDownloadedFile(vertx, 2, 12);
                })
                .compose(_ -> DataVerticle.pool.query("SELECT id, download_status FROM file_record").execute())
                .onComplete(testContext.succeeding(rows -> testContext.verify(() -> {
                    Assertions.assertEquals(1, rows.size());
                    Row stored = rows.iterator().next();
                    Assertions.assertEquals(FILE_RECORD.id(), stored.getInteger("id"));
                    Assertions.assertEquals(FileRecord.DownloadStatus.completed.name(), stored.getString("download_status"));
                    testContext.completeNow();
                })));
    }

    private static Future<FileRecord> registerDownloadedFile(Vertx vertx, long telegramId, int fileId) {
        TdApi.LocalFile local = new TdApi.LocalFile();
        local.path = "/tmp/account-%d/file.txt".formatted(telegramId);
        local.isDownloadingCompleted = true;
        TdApi.RemoteFile remote = new TdApi.RemoteFile();
        remote.uniqueId = FILE_RECORD.uniqueId();
        TdApi.File file = new TdApi.File(fileId, 7, 7, local, remote);
        TdApi.MessageDocument content = new TdApi.MessageDocument();
        content.document = new TdApi.Document("file.txt", "text/plain", null, null, file);
        content.caption = new TdApi.FormattedText("caption", null);
        TdApi.Message message = new TdApi.Message();
        message.id = 1;
        message.chatId = 1;
        message.content = content;

        ScriptedTelegramGateway gateway = new ScriptedTelegramGateway(request -> switch (request) {
            case TdApi.GetFile _ -> file;
            case TdApi.GetMessage _ -> message;
            case TdApi.GetMessageThread _ -> new TdApi.Error(400, "Message has no thread");
            default -> new TdApi.Ok();
        });
        TelegramVerticle telegram = new TelegramVerticle(
                new TelegramRecord(telegramId, "test", "/tmp/account-%d".formatted(telegramId), null), () -> gateway);
        telegram.init(vertx, vertx.getOrCreateContext());
        telegram.initializeTelegramGateway();
        telegram.client = gateway;
        return telegram.startDownload(message.chatId, message.id, fileId);
    }

    @Test
    @DisplayName("Insert failure without a stored record is propagated")
    void insertFailureWithoutRecordIsPropagated(VertxTestContext testContext) {
        doReturn(Future.succeededFuture(null))
                .when(fileRepository).getByUniqueId(FILE_RECORD.uniqueId());

        fileRepository.create(FILE_RECORD)
                .compose(_ -> fileRepository.createIfNotExist(FILE_RECORD))
                .onComplete(testContext.failing(err -> testContext.verify(() -> {
                    Assertions.assertNotNull(err);
                    verify(fileRepository, times(2)).getByUniqueId(FILE_RECORD.uniqueId());
                    testContext.completeNow();
                })));
    }
}
