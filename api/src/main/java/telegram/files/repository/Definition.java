package telegram.files.repository;

import cn.hutool.core.lang.Version;
import cn.hutool.core.util.StrUtil;
import cn.hutool.log.Log;
import cn.hutool.log.LogFactory;
import io.vertx.core.Future;
import io.vertx.mysqlclient.MySQLException;
import io.vertx.pgclient.PgException;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlClient;

import java.util.Set;
import java.util.TreeMap;

public interface Definition {

    Log log = LogFactory.get();

    String SQLITE_DUPLICATE_COLUMN = "duplicate column name";

    String PG_DUPLICATE_COLUMN = "42701";

    int MYSQL_DUPLICATE_COLUMN = 1060;

    int MYSQL_DUPLICATE_INDEX = 1061;

    int MYSQL_MISSING_INDEX = 1091;

    Set<Integer> MYSQL_ALREADY_APPLIED = Set.of(MYSQL_DUPLICATE_COLUMN, MYSQL_DUPLICATE_INDEX, MYSQL_MISSING_INDEX);

    String getScheme();

    default TreeMap<Version, String[]> getMigrations() {
        return new TreeMap<>();
    }

    default Future<Void> createTable(SqlClient sqlClient) {
        return sqlClient
                .query(getScheme())
                .execute()
                .onFailure(err -> log.error("Failed to create table: %s".formatted(err.getMessage())))
                .mapEmpty();
    }

    default Future<Void> migrate(SqlClient sqlClient, Version lastVersion, Version currentVersion) {
        TreeMap<Version, String[]> migrations = getMigrations();
        if (migrations.isEmpty()) {
            return Future.succeededFuture();
        }
        boolean fromInclusive = lastVersion.equals(currentVersion);
        Future<Void> migrated = Future.succeededFuture();
        for (String[] queries : migrations.subMap(lastVersion, fromInclusive, currentVersion, true).values()) {
            for (String sql : queries) {
                migrated = migrated.compose(_ -> executeOnce(sqlClient, sql));
            }
        }
        return migrated;
    }

    default Future<Void> createIndexes(Pool pool) {
        return Future.succeededFuture();
    }

    static Future<Void> executeOnce(SqlClient sqlClient, String sql) {
        return sqlClient.query(sql).execute().<Void>mapEmpty().recover(e -> {
            if (!isAlreadyApplied(e)) {
                log.error("Failed to update the database schema: {} ({})", sql, e.getMessage());
                return Future.failedFuture(e);
            }
            log.debug("Schema update already applied: {} ({})", sql, e.getMessage());
            return Future.succeededFuture();
        });
    }

    private static boolean isAlreadyApplied(Throwable e) {
        return switch (e) {
            case PgException postgres -> PG_DUPLICATE_COLUMN.equals(postgres.getSqlState());
            case MySQLException mysql -> MYSQL_ALREADY_APPLIED.contains(mysql.getErrorCode());
            default -> StrUtil.contains(e.getMessage(), SQLITE_DUPLICATE_COLUMN);
        };
    }
}
