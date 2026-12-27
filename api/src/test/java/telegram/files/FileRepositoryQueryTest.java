package telegram.files;

import io.vertx.core.Vertx;
import io.vertx.jdbcclient.JDBCConnectOptions;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.junit5.VertxExtension;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.Tuple;
import org.jooq.lambda.tuple.Tuple3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import telegram.files.repository.FileRecord;
import telegram.files.repository.impl.FileRepositoryImpl;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith(VertxExtension.class)
class FileRepositoryQueryTest {
    private Pool pool;
    private FileRepositoryImpl repository;

    @BeforeEach
    void setUp(Vertx vertx) throws Exception {
        pool = JDBCPool.pool(vertx, new JDBCConnectOptions().setJdbcUrl("jdbc:sqlite::memory:"),
                new PoolOptions().setMaxSize(1));
        repository = new FileRepositoryImpl(pool);
        pool.query(FileRecord.SCHEME).execute().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var day = LocalDate.of(2025, 3, 10);
        long start = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long next = day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        pool.preparedQuery("""
                INSERT INTO file_record (id, unique_id, telegram_id, chat_id, message_id, type, size,
                    file_name, caption, tags, download_status, transfer_status, message_thread_id,
                    date, completion_date, has_sensitive_content, downloaded_size)
                VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0)
                """).executeBatch(List.of(
                row(1, 10, "photo", 1024, "lake.jpg", "", "blue", "completed", "idle", 7, start, next),
                row(2, 10, "video", 2048, "clip.mp4", "lake", "red", "completed", "completed", 7, next - 1, start),
                row(3, 10, "file", 2048, "lake.txt", "", "red", "idle", "idle", 8, next, null),
                row(4, 10, "photo", 3072, "hill.jpg", "", "green", "completed", "idle", 8, start - 1, next - 1),
                row(5, 10, "thumbnail", 1024, "lake.jpg", "", "blue", "completed", "idle", 7, start, start),
                row(6, 20, "photo", 1024, "lake.jpg", "", "blue", "completed", "idle", 7, start, start)
        )).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static Tuple row(int id, int chat, String type, int size, String name, String caption, String tags,
                             String download, String transfer, int thread, long sentMillis, Long completedMillis) {
        return Tuple.of(id, "file-" + id, chat, id, type, size, name, caption, tags,
                download, transfer, thread, sentMillis / 1000, completedMillis);
    }

    @AfterEach
    void close() throws Exception {
        pool.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private Tuple3<List<FileRecord>, Long, Long> page(long chat, Map<String, String> filters,
                                                     long total, Long... expected) throws Exception {
        var result = repository.getFiles(chat, filters).toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS);
        assertEquals(List.of(expected), result.v1.stream().map(FileRecord::messageId).toList());
        assertEquals(expected.length == 0 ? 0L : expected[expected.length - 1], result.v2);
        assertEquals(total, result.v3);
        return result;
    }

    @Test
    void excludesThumbnailsAndKeepsTotalsAcrossDefaultPages() throws Exception {
        page(0, Map.of("type", "all"), 5, 6L, 4L, 3L, 2L, 1L);
        var first = page(10, Map.of("limit", "2"), 4, 4L, 3L);
        var second = page(10, Map.of("fromMessageId", first.v2.toString()), 4, 2L, 1L);
        page(10, Map.of("fromMessageId", second.v2.toString()), 4);
        page(10, Map.of("search", "absent"), 0);
    }

    @Test
    void combinesSearchAndMediaFiltersWithChatScope() throws Exception {
        page(10, Map.of("search", "lake"), 3, 3L, 2L, 1L);
        page(10, Map.of("type", "media", "search", "lake"), 2, 2L, 1L);
        page(10, Map.of("type", "photo"), 2, 4L, 1L);
        page(10, Map.of("tags", "blue, ,red"), 3, 3L, 2L, 1L);
        page(10, Map.of("tags", "red", "type", "media"), 1, 2L);
        page(10, Map.of("messageThreadId", "7"), 2, 2L, 1L);
        page(10, Map.of("downloadStatus", "completed", "transferStatus", "idle"), 2, 4L, 1L);
    }

    @Test
    void includesBothRangeEdgesForSecondsMillisecondsAndKilobytes() throws Exception {
        String range = "2025-03-10,2025-03-10";
        page(10, Map.of("dateType", "sent", "dateRange", range), 2, 2L, 1L);
        page(10, Map.of("dateType", "completed", "dateRange", range), 2, 4L, 2L);
        page(10, Map.of("sizeRange", "1,2", "sizeUnit", "KB"), 3, 3L, 2L, 1L);
        page(10, Map.of("sizeRange", "2,3", "sizeUnit", "KB"), 3, 4L, 3L, 2L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"asc", "desc"})
    void resumesInTheMiddleOfATieWithoutSkippingOrRepeatingFiles(String order) throws Exception {
        var filters = new HashMap<>(Map.of("sort", "size", "order", order, "limit", "2"));
        boolean ascending = order.equals("asc");
        var first = page(10, filters, 4, ascending ? 1L : 4L, 3L);
        filters.put("fromMessageId", first.v2.toString());
        filters.put("fromSortField", Long.toString(first.v1.getLast().size()));
        page(10, filters, 4, 2L, ascending ? 4L : 1L);
    }

    @Test
    void completionSortOmitsUnfinishedFilesAndUnknownSortUsesDefaultOrder() throws Exception {
        page(10, Map.of("sort", "completion_date", "order", "asc"), 3, 2L, 4L, 1L);
        page(10, Map.of("sort", "unknown", "order", "asc"), 4, 4L, 3L, 2L, 1L);
        page(10, Map.of("sort", "size", "order", "unknown"), 4, 4L, 3L, 2L, 1L);
    }
}
