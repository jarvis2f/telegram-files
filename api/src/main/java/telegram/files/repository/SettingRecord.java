package telegram.files.repository;

import cn.hutool.core.lang.Version;
import cn.hutool.core.map.MapUtil;
import io.vertx.sqlclient.templates.RowMapper;
import io.vertx.sqlclient.templates.TupleMapper;
import telegram.files.Config;

import java.util.Map;
import java.util.TreeMap;

public record SettingRecord(String key, String value) {

    public static final String KEY_FIELD = Config.isMysql() ? "`key`" : "key";

    public static final String SCHEME = """
            CREATE TABLE IF NOT EXISTS setting_record
            (
                %s      VARCHAR(255) PRIMARY KEY,
                value   TEXT
            )
            """.formatted(KEY_FIELD);

    public static final TreeMap<Version, String[]> MIGRATIONS = new TreeMap<>(MapUtil.ofEntries(
            MapUtil.entry(new Version("0.4.3"), new String[]{
                    "DROP TABLE IF EXISTS share_job;",
                    "DROP TABLE IF EXISTS seed_node_identity;",
                    "DROP TABLE IF EXISTS installation_identity;",
                    "DROP TABLE IF EXISTS share_source;",
                    "DROP TABLE IF EXISTS node_task_execution;",
                    "DROP TABLE IF EXISTS disk_reservation;",
                    "DROP TABLE IF EXISTS torrent_record;",
                    "DROP TABLE IF EXISTS torrent_statistic_event;",
                    "DROP TABLE IF EXISTS torrent_upload_session;",
                    "DELETE FROM setting_record WHERE %s = 'shareEnabled';".formatted(KEY_FIELD)
            })
    ));

    public static class SettingRecordDefinition implements Definition {
        @Override
        public String getScheme() {
            return SCHEME;
        }

        @Override
        public TreeMap<Version, String[]> getMigrations() {
            return MIGRATIONS;
        }
    }

    public static RowMapper<SettingRecord> ROW_MAPPER = row ->
            new SettingRecord(row.getString("key"),
                    row.getString("value")
            );

    public static TupleMapper<SettingRecord> PARAM_MAPPER = TupleMapper.mapper(r ->
            Map.ofEntries(Map.entry("key", r.key()),
                    Map.entry("value", r.value())
            ));
}
