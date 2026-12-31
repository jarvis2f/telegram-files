package telegram.files;


import cn.hutool.core.collection.IterUtil;
import cn.hutool.core.lang.Version;
import cn.hutool.log.Log;
import cn.hutool.log.LogFactory;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.VertxException;
import io.vertx.jdbcclient.JDBCConnectOptions;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import telegram.files.repository.FileRecord;
import telegram.files.repository.SettingKey;
import telegram.files.repository.SettingRecord;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@ExtendWith(VertxExtension.class)
public class DataVerticleMigrationTest {

    private static final Log log = LogFactory.get();

    @BeforeAll
    static void setUp() {
        DataVerticleTest.printDBInfo();
    }

    @AfterEach
    void tearDown(Vertx vertx, VertxTestContext testContext) {
        DataVerticleTest.clear(vertx)
                .onComplete(v -> {
                    if (v.failed()) {
                        testContext.failNow(v.cause());
                    } else {
                        testContext.completeNow();
                    }
                });
    }

    @Test
    @DisplayName("Test new database initialization")
    void testNewDatabaseInitialization(Vertx vertx, VertxTestContext testContext) {
        initializeEmptyDatabase(vertx, testContext)
                .compose(v -> DataVerticle.settingRepository.getByKey(SettingKey.version))
                .onComplete(testContext.succeeding(version -> testContext.verify(() -> {
                    Assertions.assertEquals(new Version(Start.VERSION), version);
                    testContext.completeNow();
                })));
    }

    @Test
    @EnabledIf("telegram.files.Config#isSqlite")
    @DisplayName("Test the retained size of the SQLite write-ahead log is limited")
    void testSqliteJournalSizeLimit(Vertx vertx) {
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));

        var result = MessyUtils.await(DataVerticle.pool.query("PRAGMA journal_size_limit").execute());

        Assertions.assertEquals(64 * 1024 * 1024, result.iterator().next().getInteger(0));
    }

    @Test
    @DisplayName("Test legacy database migration (pre-0.1.7, no version)")
    void testLegacyDatabaseMigration(Vertx vertx, VertxTestContext testContext) {
        initializeLegacyDatabase(vertx)
                .compose(v -> vertx.deployVerticle(new DataVerticle()))
                .compose(v -> DataVerticle.pool.getConnection())
                .compose(conn -> conn.query(getColumnsQuery()).execute()
                        .compose(result -> {
                            testContext.verify(() -> {
                                // Verify whether there are new columns
                                Set<String> columnNames = IterUtil.toList(result).stream()
                                        .map(row -> row.getString("name"))
                                        .collect(Collectors.toSet());
                                Assertions.assertTrue(columnNames.contains("start_date"));
                                Assertions.assertTrue(columnNames.contains("completion_date"));
                            });
                            return conn.close();
                        }))
                .compose(v -> DataVerticle.settingRepository.getByKey(SettingKey.version))
                .onComplete(testContext.succeeding(version -> testContext.verify(() -> {
                    Assertions.assertEquals(new Version(Start.VERSION), version);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test migration from 0.1.6 to current version")
    void testOldVersionMigration(Vertx vertx, VertxTestContext testContext) {
        initializeOldVersionDatabase(vertx)
                .compose(v -> vertx.deployVerticle(new DataVerticle()))
                .compose(v -> DataVerticle.pool.getConnection())
                .compose(conn -> conn.query(getColumnsQuery()).execute()
                        .compose(result -> {
                            testContext.verify(() -> {
                                // Verify whether there are new columns
                                Set<String> columnNames = IterUtil.toList(result).stream()
                                        .map(row -> row.getString("name"))
                                        .collect(Collectors.toSet());
                                Assertions.assertTrue(columnNames.contains("start_date"));
                                Assertions.assertTrue(columnNames.contains("completion_date"));
                            });
                            return conn.close();
                        }))
                .compose(v -> DataVerticle.settingRepository.getByKey(SettingKey.version))
                .onComplete(testContext.succeeding(version -> testContext.verify(() -> {
                    Assertions.assertEquals(new Version(Start.VERSION), version);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test migration from 0.4.2 removes legacy share tables and shareEnabled setting")
    void testShareCleanupMigrationFrom042(Vertx vertx, VertxTestContext testContext) {
        initialize042ShareDatabase(vertx)
                .compose(v -> vertx.deployVerticle(new DataVerticle()))
                .compose(v -> DataVerticle.pool.getConnection())
                .compose(conn -> conn.query(getLegacyShareTablesQuery()).execute()
                        .compose(result -> {
                            testContext.verify(() -> Assertions.assertEquals(0, result.size()));
                            return conn.close();
                        }))
                .compose(v -> DataVerticle.settingRepository.getByKeys(List.of("shareEnabled", "uniqueOnly", "version")))
                .onComplete(testContext.succeeding(records -> testContext.verify(() -> {
                    Set<String> keys = records.stream().map(SettingRecord::key).collect(Collectors.toSet());
                    Assertions.assertFalse(keys.contains("shareEnabled"));
                    Assertions.assertTrue(keys.contains("uniqueOnly"));
                    String version = records.stream()
                            .filter(r -> "version".equals(r.key()))
                            .map(SettingRecord::value)
                            .findFirst()
                            .orElse(null);
                    Assertions.assertEquals(Start.VERSION, version);
                    testContext.completeNow();
                })));
    }

    @Test
    @DisplayName("Test migration from 0.4.2 keeps one complete record per file")
    void testDuplicateRecordsMigrationFrom042(Vertx vertx) {
        create042Database(vertx, DUPLICATE_FILES);

        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));

        assertUpgradedDatabase(vertx);
    }

    @Test
    @DisplayName("Test migration from 0.4.2 repairs the download status of transferred files")
    void testTransferredFilesMigrationFrom042(Vertx vertx) {
        create042Database(vertx, """
                INSERT INTO file_record (id, unique_id, telegram_id, date, type, download_status, transfer_status)
                VALUES (1, 'reset', 1, 1, 'video', 'idle', 'completed'),
                       (2, 'failed', 1, 1, 'video', 'error', 'completed'),
                       (3, 'downloading-again', 1, 1, 'video', 'downloading', 'completed'),
                       (4, 'never-downloaded', 1, 1, 'video', 'idle', 'idle'),
                       (5, 'reset', 2, 2, 'video', 'completed', 'idle')
                """);

        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));

        Assertions.assertEquals(List.of("1 reset completed", "2 failed completed", "3 downloading-again downloading", "4 never-downloaded idle"),
                executeQuery(vertx, "SELECT * FROM file_record ORDER BY id").stream()
                        .map(row -> "%d %s %s".formatted(row.getInteger("id"), row.getString("unique_id"), row.getString("download_status")))
                        .toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INDEX uk_file_unique_id ON file_record (unique_id)",
            "UNIQUE INDEX uk_file_unique_id ON file_record (id, unique_id)"
    })
    @DisplayName("Test migration from 0.4.2 stops while the unique index is wrong and completes after a restart")
    void testMigrationStopsWithoutUniqueIndex(String wrongIndex, Vertx vertx) {
        assertUpgradeWaitsForUniqueIndex(wrongIndex, vertx);
    }

    @Test
    @DisabledIf("telegram.files.Config#isMysql")
    @DisplayName("Test migration from 0.4.2 stops while the unique index is partial and completes after a restart")
    void testMigrationStopsWithPartialUniqueIndex(Vertx vertx) {
        assertUpgradeWaitsForUniqueIndex(
                "UNIQUE INDEX uk_file_unique_id ON file_record (unique_id) WHERE transfer_status = 'completed'", vertx);
    }

    private void assertUpgradeWaitsForUniqueIndex(String wrongIndex, Vertx vertx) {
        create042Database(vertx, DUPLICATE_FILES, "CREATE " + wrongIndex);

        assertUpgradeFails(vertx);
        assertIndexed(vertx, "idx_file_unique_id", true);

        executeQuery(vertx, "DROP INDEX uk_file_unique_id" + (Config.isMysql() ? " ON file_record" : ""));
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));
        assertUpgradedDatabase(vertx);
    }

    @Test
    @EnabledIf("telegram.files.Config#isSqlite")
    @DisplayName("Test a failed unique index keeps the duplicates until the migration completes")
    void testFailedUniqueIndexKeepsDuplicates(Vertx vertx) {
        create042Database(vertx, DUPLICATE_FILES, "CREATE TABLE uk_file_unique_id (id INT)");

        assertUpgradeFails(vertx);
        assertIndexed(vertx, "idx_file_unique_id", true);
        Assertions.assertEquals(6, files(vertx).size());

        executeQuery(vertx, "DROP TABLE uk_file_unique_id");
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));
        assertUpgradedDatabase(vertx);
    }

    @Test
    @EnabledIf("telegram.files.Config#isSqlite")
    @DisplayName("Test a failed migration query does not change the version")
    void testFailedMigrationQueryStopsTheUpgrade(Vertx vertx) {
        create042Database(vertx, DUPLICATE_FILES, "CREATE VIEW share_job AS SELECT 1");

        assertUpgradeFails(vertx);

        executeQuery(vertx, "DROP VIEW share_job");
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));
        assertUpgradedDatabase(vertx);
    }

    @Test
    @DisplayName("Test an upgrade interrupted before the version was saved completes after a restart")
    void testInterruptedMigrationCompletesAfterRestart(Vertx vertx) {
        create042Database(vertx, DUPLICATE_FILES);
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()).compose(vertx::undeploy));
        executeQuery(vertx, "CREATE INDEX idx_file_unique_id ON file_record (unique_id)");
        executeQuery(vertx, "UPDATE setting_record SET value = '0.4.2' WHERE %s = 'version'".formatted(SettingRecord.KEY_FIELD));

        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));

        assertUpgradedDatabase(vertx);
    }

    @Test
    @EnabledIf("telegram.files.Config#isSqlite")
    @DisplayName("Test a new database is not initialized without the unique index")
    void testNewDatabaseNeedsUniqueIndex(Vertx vertx) {
        executeQueries(vertx, List.of("CREATE VIEW uk_file_unique_id AS SELECT 1"));

        Assertions.assertThrows(Exception.class, () -> MessyUtils.await(vertx.deployVerticle(new DataVerticle())));
        Assertions.assertEquals(List.of(), savedVersions(vertx));

        executeQuery(vertx, "DROP VIEW uk_file_unique_id");
        MessyUtils.await(vertx.deployVerticle(new DataVerticle()));
        Assertions.assertEquals(List.of(Start.VERSION), savedVersions(vertx));
        assertIndexed(vertx, "uk_file_unique_id", true);
    }

    private static final String DUPLICATE_FILES = """
            INSERT INTO file_record (id, unique_id, telegram_id, chat_id, message_id, date, has_sensitive_content, size, downloaded_size, type, local_path, download_status, transfer_status)
            VALUES (2989, 'transferred', 1, 10, 100, 1, FALSE, 1, 1, 'video', '/archive/video.mp4', 'completed', 'completed'),
                   (4338, 'transferred', 2, 20, 200, 2, FALSE, 1, 0, 'video', NULL, 'idle', 'idle'),
                   (7, 'photo', 1, 10, 101, 1, FALSE, 1, 1, 'photo', '/downloads/photo.jpg', 'completed', 'idle'),
                   (8, 'photo', 1, 10, 101, 2, FALSE, 1, 1, 'thumbnail', '/downloads/thumbnail.jpg', 'completed', 'idle'),
                   (11, 'never-downloaded', 1, 10, 102, 1, FALSE, 1, 0, 'file', NULL, 'idle', 'idle'),
                   (12, 'never-downloaded', 2, 20, 202, 2, FALSE, 1, 0, 'file', NULL, 'idle', 'idle')
            """;

    private void assertUpgradedDatabase(Vertx vertx) {
        Assertions.assertEquals(List.of(Start.VERSION), savedVersions(vertx));
        assertIndexed(vertx, "uk_file_unique_id", true);
        assertIndexed(vertx, "idx_file_unique_id", false);
        Assertions.assertEquals(List.of(
                "7 photo 1 10 101 photo /downloads/photo.jpg completed idle",
                "12 never-downloaded 2 20 202 file null idle idle",
                "2989 transferred 1 10 100 video /archive/video.mp4 completed completed"
        ), files(vertx));
        Assertions.assertThrows(Exception.class, () -> executeQuery(vertx, "INSERT INTO file_record (id, unique_id) VALUES (13, 'photo')"));
    }

    private void assertUpgradeFails(Vertx vertx) {
        Assertions.assertThrows(Exception.class, () -> MessyUtils.await(vertx.deployVerticle(new DataVerticle())));
        Assertions.assertEquals(List.of("0.4.2"), savedVersions(vertx));
    }

    private void assertIndexed(Vertx vertx, String index, boolean isExpected) {
        String query = Config.isSqlite() ? "SELECT name FROM pragma_index_list('file_record') WHERE name = '%s'"
                : Config.isPostgres() ? "SELECT indexname FROM pg_indexes WHERE tablename = 'file_record' AND indexname = '%s'"
                : "SELECT index_name FROM information_schema.statistics WHERE table_schema = DATABASE() AND index_name = '%s'";
        Assertions.assertEquals(isExpected, !executeQuery(vertx, query.formatted(index)).isEmpty(), index);
    }

    private List<String> savedVersions(Vertx vertx) {
        return executeQuery(vertx, "SELECT value FROM setting_record WHERE %s = 'version'".formatted(SettingRecord.KEY_FIELD))
                .stream()
                .map(row -> row.getString("value"))
                .toList();
    }

    private List<String> files(Vertx vertx) {
        List<String> columns = List.of("id", "unique_id", "telegram_id", "chat_id", "message_id", "type", "local_path", "download_status", "transfer_status");
        return executeQuery(vertx, "SELECT * FROM file_record ORDER BY id")
                .stream()
                .map(row -> columns.stream().map(column -> String.valueOf(row.getValue(column))).collect(Collectors.joining(" ")))
                .toList();
    }

    private List<Row> executeQuery(Vertx vertx, String query) {
        return MessyUtils.await(openDatabase(vertx).compose(sqlClient -> sqlClient.query(query).execute()
                .map(rows -> IterUtil.toList(rows))
                .eventually(() -> sqlClient.close())));
    }

    private void create042Database(Vertx vertx, String... queries) {
        executeQueries(vertx, Stream.concat(Stream.of(
                "CREATE TABLE setting_record (%s VARCHAR(255) PRIMARY KEY, value TEXT)".formatted(SettingRecord.KEY_FIELD),
                "INSERT INTO setting_record (%s, value) VALUES ('version', '0.4.2')".formatted(SettingRecord.KEY_FIELD),
                FileRecord.SCHEME,
                "CREATE INDEX idx_file_unique_id ON file_record (unique_id)"
        ), Stream.of(queries)).toList());
    }

    private void executeQueries(Vertx vertx, List<String> queries) {
        SqlClient sqlClient = MessyUtils.await(createTempSqlClient(vertx));
        queries.forEach(query -> MessyUtils.await(sqlClient.query(query).execute()));
        MessyUtils.await(sqlClient.close());
    }

    private Future<Void> initializeEmptyDatabase(Vertx vertx, VertxTestContext testContext) {
        return vertx.deployVerticle(new DataVerticle())
                .compose(id -> {
                    // Verify that the database has been fully initialized
                    return DataVerticle.pool.getConnection()
                            .compose(conn -> conn.query(getTablesQuery()).execute()
                                    .compose(result -> {
                                        testContext.verify(() -> {
                                            Assertions.assertEquals(DataVerticle.definitions.size(), result.size());
                                        });
                                        return conn.close();
                                    }));
                })
                .mapEmpty();
    }

    private static final String FILE_RECORD_SCHEME_016 = """
            CREATE TABLE file_record
            (
                id                  INT,
                unique_id           VARCHAR(255),
                telegram_id         BIGINT,
                chat_id             BIGINT,
                message_id          BIGINT,
                date                INT,
                has_sensitive_content BOOLEAN,
                size                BIGINT,
                downloaded_size     BIGINT,
                type                VARCHAR(255),
                mime_type           VARCHAR(255),
                file_name           VARCHAR(255),
                thumbnail           VARCHAR(255),
                caption             VARCHAR(255),
                local_path          VARCHAR(255),
                download_status     VARCHAR(255),
                PRIMARY KEY (id, unique_id)
            )
            """;

    private Future<Void> initializeLegacyDatabase(Vertx vertx) {
        // Create an old version database without a version field
        return Future.succeededFuture()
                .compose(v -> createTempSqlClient(vertx))
                .compose(sqlClient -> sqlClient.query(FILE_RECORD_SCHEME_016).execute()
                        .compose(v2 -> sqlClient.query("""
                                INSERT INTO file_record (id, unique_id, file_name)
                                VALUES (1, '123', 'test.txt')
                                """).execute())
                        .eventually(() -> sqlClient.close())
                )
                .mapEmpty();
    }

    private Future<Void> initializeOldVersionDatabase(Vertx vertx) {
        // Create a database with a version field but a lower version
        return Future.succeededFuture()
                .compose(v -> createTempSqlClient(vertx))
                .compose(sqlClient -> sqlClient.query("""
                                CREATE TABLE setting_record (
                                    %s VARCHAR(255) PRIMARY KEY,
                                    value TEXT NOT NULL
                                )
                                """.formatted(SettingRecord.KEY_FIELD)).execute()
                        .compose(v2 -> sqlClient.query("""
                                INSERT INTO setting_record (%s, value)
                                VALUES ('version', '0.1.6')
                                """.formatted(SettingRecord.KEY_FIELD)).execute())
                        .compose(v3 -> sqlClient.query(FILE_RECORD_SCHEME_016).execute())
                        .eventually(() -> sqlClient.close())
                )
                .mapEmpty();
    }

    private Future<Void> initialize042ShareDatabase(Vertx vertx) {
        List<String> legacyTables = List.of(
                "share_job",
                "seed_node_identity",
                "installation_identity",
                "share_source",
                "node_task_execution",
                "disk_reservation",
                "torrent_record",
                "torrent_statistic_event",
                "torrent_upload_session"
        );
        return Future.succeededFuture()
                .compose(v -> createTempSqlClient(vertx))
                .compose(sqlClient -> {
                    Future<Void> setup = sqlClient.query("""
                                    CREATE TABLE setting_record (
                                        %s VARCHAR(255) PRIMARY KEY,
                                        value TEXT
                                    )
                                    """.formatted(SettingRecord.KEY_FIELD)).execute()
                            .compose(_ -> sqlClient.query("""
                                    INSERT INTO setting_record (%s, value) VALUES ('version', '0.4.2')
                                    """.formatted(SettingRecord.KEY_FIELD)).execute())
                            .compose(_ -> sqlClient.query("""
                                    INSERT INTO setting_record (%s, value) VALUES ('shareEnabled', 'true')
                                    """.formatted(SettingRecord.KEY_FIELD)).execute())
                            .compose(_ -> sqlClient.query("""
                                    INSERT INTO setting_record (%s, value) VALUES ('uniqueOnly', 'true')
                                    """.formatted(SettingRecord.KEY_FIELD)).execute())
                            .mapEmpty();
                    for (String table : legacyTables) {
                        setup = setup.compose(_ -> sqlClient.query(
                                "CREATE TABLE %s (id VARCHAR(64) PRIMARY KEY)".formatted(table)
                        ).execute().mapEmpty());
                    }
                    return setup.eventually(() -> sqlClient.close());
                })
                .mapEmpty();
    }

    private Future<SqlClient> openDatabase(Vertx vertx) {
        return Config.isSqlite()
                ? createTempSqlClient(vertx)
                : Future.succeededFuture(DataVerticle.createSqlClient(vertx, DataVerticle.getSqlConnectOptions()));
    }

    private Future<SqlClient> createTempSqlClient(Vertx vertx) {
        if (Config.isSqlite()) {
            return Future.succeededFuture(JDBCPool.pool(vertx,
                    new JDBCConnectOptions()
                            .setJdbcUrl("jdbc:sqlite:%s".formatted(DataVerticle.getDataPath())),
                    new PoolOptions().setMaxSize(1).setName("temp-pool")
            ));
        } else if (Config.isPostgres() || Config.isMysql()) {
            SqlClient sqlClient = DataVerticle.createSqlClient(vertx, DataVerticle.createDefaultOptions());
            String createDatabaseQuery;
            if (Config.isPostgres()) {
                createDatabaseQuery = """
                        CREATE DATABASE "%s";
                        """.formatted(Config.DB_NAME);
            } else {
                createDatabaseQuery = """
                        CREATE DATABASE `%s` collate utf8mb4_bin;
                        """.formatted(Config.DB_NAME);
            }

            return sqlClient.query(createDatabaseQuery)
                    .execute()
                    .onSuccess(r -> log.info("Database created"))
                    .onFailure(err -> log.error("Failed to create database: %s".formatted(err.getMessage())))
                    .map(DataVerticle.createSqlClient(vertx, DataVerticle.getSqlConnectOptions()));
        } else {
            throw new VertxException("Unsupported database type");
        }
    }

    private String getColumnsQuery() {
        return getColumnsQuery("file_record");
    }

    private String getColumnsQuery(String tableName) {
        String getColumnsQuery;
        if (Config.isPostgres()) {
            getColumnsQuery = """
                    SELECT column_name as name FROM information_schema.columns
                    WHERE table_name = '%s'
                    """.formatted(tableName);
        } else if (Config.isMysql()) {
            getColumnsQuery = """
                    SELECT column_name as name FROM information_schema.columns
                    WHERE table_name = '%s'
                    """.formatted(tableName);
        } else {
            getColumnsQuery = """
                    PRAGMA table_info(%s)
                    """.formatted(tableName);
        }
        return getColumnsQuery;
    }

    private String getTablesQuery() {
        String getTablesQuery;
        if (Config.isPostgres()) {
            getTablesQuery = """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_name IN ('setting_record', 'telegram_record', 'file_record', 'statistic_record', 'admin_account', 'admin_session', 'admin_bootstrap_token', 'admin_recovery_token', 'admin_security_event')
                    """;
        } else if (Config.isMysql()) {
            getTablesQuery = """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name IN ('setting_record', 'telegram_record', 'file_record', 'statistic_record', 'admin_account', 'admin_session', 'admin_bootstrap_token', 'admin_recovery_token', 'admin_security_event')
                    """;
        } else {
            getTablesQuery = """
                    SELECT name FROM sqlite_master
                    WHERE type='table' AND name IN ('setting_record', 'telegram_record', 'file_record', 'statistic_record', 'admin_account', 'admin_session', 'admin_bootstrap_token', 'admin_recovery_token', 'admin_security_event')
                    """;
        }
        return getTablesQuery;
    }

    private String getLegacyShareTablesQuery() {
        String tableList = "'share_job', 'seed_node_identity', 'installation_identity', 'share_source', 'node_task_execution', 'disk_reservation', 'torrent_record', 'torrent_statistic_event', 'torrent_upload_session'";
        if (Config.isPostgres()) {
            return """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_name IN (%s)
                    """.formatted(tableList);
        } else if (Config.isMysql()) {
            return """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name IN (%s)
                    """.formatted(tableList);
        } else {
            return """
                    SELECT name FROM sqlite_master
                    WHERE type='table' AND name IN (%s)
                    """.formatted(tableList);
        }
    }
}
