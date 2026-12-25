package telegram.files;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import telegram.files.repository.FileRecord;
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
