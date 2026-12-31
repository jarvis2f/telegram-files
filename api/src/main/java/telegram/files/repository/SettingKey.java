package telegram.files.repository;

import cn.hutool.core.convert.Convert;
import cn.hutool.core.lang.Version;
import cn.hutool.core.util.StrUtil;
import io.vertx.core.json.JsonObject;

import java.util.function.Function;

public enum SettingKey {
    version(Version::new),
    uniqueOnly(Convert::toBool, false),
    imageLoadSize,
    alwaysHide(Convert::toBool, false),
    showSensitiveContent(Convert::toBool, false),
    automation(value -> StrUtil.isBlank(value) ? null : new JsonObject(value).mapTo(SettingAutoRecords.class)),
    automationQueue(value -> new JsonObject(value).mapTo(SettingAutomationQueue.class), SettingAutomationQueue.EMPTY),
    /**
     * Auto download limit for each telegram account
     */
    autoDownloadLimit(Convert::toInt),
    autoDownloadTimeLimited(value -> StrUtil.isBlank(value) ? null : new JsonObject(value).mapTo(SettingTimeLimitedDownload.class)),
    /**
     * Automatically preload thumbnails while browsing files.
     */
    thumbnailAutoLoad(Convert::toBool, false),
    proxys(value -> StrUtil.isBlank(value) ? null : new JsonObject(value).mapTo(SettingProxyRecords.class)),
    /**
     * Interval for calculating average speed, in seconds
     */
    avgSpeedInterval(Convert::toInt, 5 * 60),
    /**
     * Minutes an unused TDLib account stays open before its database is closed.
     * A value of 0 disables idle sleep.
     */
    tdlibIdleTimeoutMinutes(Convert::toInt, 0),
    /**
     * Speed units for displaying download speed, e.g., "bits" or "bytes"
     */
    speedUnits(Function.identity(), "bits"),
    tags(value -> StrUtil.isBlank(value) ? null : StrUtil.split(value, ","));

    public final Function<String, ?> converter;

    public final Object defaultValue;

    SettingKey() {
        this(Function.identity(), null);
    }

    SettingKey(Function<String, ?> converter) {
        this(converter, null);
    }

    SettingKey(Function<String, ?> converter, Object defaultValue) {
        this.converter = converter;
        this.defaultValue = defaultValue;
    }
}
