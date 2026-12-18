package com.zifang.z.observer.admin.store;

import com.zifang.util.json.JsonUtil;
import com.zifang.z.olap.ColumnType;
import com.zifang.z.olap.OlapDb;
import com.zifang.z.olap.TableSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * 基于自研 z-olap 列式库的日志/链路持久化。
 *
 * <p>每条记录落成 {@code records(ts, payload)} 两列，payload 保留完整 JSON，
 * 启动时按 ts 回放；z-olap 的 WAL 负责崩溃恢复，关闭时自动 flush 为列式段。
 * 目录不可用时回退内存模式，不阻断收端启动。
 */
public final class OlapRecordPersistence<T> implements StorePersistence<T> {

    private static final Logger LOG = LogManager.getLogger(OlapRecordPersistence.class);
    private static final String TABLE = "records";

    private final OlapDb db;
    private final Class<T> type;
    private final ToLongFunction<T> timestampExtractor;
    private final Path directory;
    private final boolean inMemory;
    private final boolean degraded;
    private final String degradationReason;

    private OlapRecordPersistence(OlapDb db, Class<T> type, ToLongFunction<T> timestampExtractor,
                                  Path directory, boolean inMemory, boolean degraded,
                                  String degradationReason) {
        this.db = db;
        this.type = type;
        this.timestampExtractor = timestampExtractor;
        this.directory = directory;
        this.inMemory = inMemory;
        this.degraded = degraded;
        this.degradationReason = degradationReason;
        TableSchema schema = TableSchema.builder(TABLE)
                .column("ts", ColumnType.TIMESTAMP, false)
                .column("payload", ColumnType.STRING, false)
                .partitionBy("ts", 3_600_000L)
                .build();
        db.createTableIfNotExists(schema);
    }

    public static <T> OlapRecordPersistence<T> open(Path dir, Class<T> type,
                                                     ToLongFunction<T> timestampExtractor,
                                                     String what) {
        if (dir == null) {
            return inMemory(type, timestampExtractor, what);
        }
        try {
            OlapDb opened = OlapDb.open(dir);
            LOG.info("{}持久化使用 z-olap: dir={}", what, dir);
            return new OlapRecordPersistence<T>(opened, type, timestampExtractor, dir, false, false, null);
        } catch (Throwable e) {
            String reason = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.warn("{} z-olap 目录不可用，回退内存模式: dir={} 原因={}", what, dir, reason);
            OlapRecordPersistence<T> fallback = inMemory(type, timestampExtractor, what);
            return new OlapRecordPersistence<T>(fallback.db, type, timestampExtractor, dir, true, true, reason);
        }
    }

    private static <T> OlapRecordPersistence<T> inMemory(Class<T> type,
                                                         ToLongFunction<T> timestampExtractor,
                                                         String what) {
        LOG.info("{}持久化使用 z-olap 内存模式（不落盘）", what);
        return new OlapRecordPersistence<T>(OlapDb.inMemory(), type, timestampExtractor, null, true, false, null);
    }

    @Override
    public synchronized List<T> loadAll() {
        List<T> out = new ArrayList<T>();
        List<Map<String, Object>> rows = db.query("SELECT ts, payload FROM " + TABLE + " ORDER BY ts");
        for (Map<String, Object> row : rows) {
            Object payload = row.get("payload");
            if (payload == null) {
                continue;
            }
            try {
                T item = JsonUtil.fromJson(String.valueOf(payload), type);
                if (item != null) {
                    out.add(item);
                }
            } catch (RuntimeException e) {
                LOG.warn("跳过损坏的 z-olap {}记录: {}", type.getSimpleName(), e.getMessage());
            }
        }
        return out;
    }

    @Override
    public synchronized void append(T item) {
        if (item == null) {
            return;
        }
        long ts = timestampExtractor.applyAsLong(item);
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("ts", ts);
        row.put("payload", JsonUtil.toJson(item));
        db.append(TABLE, row);
    }

    @Override
    public synchronized void close() {
        try {
            db.close();
        } catch (RuntimeException e) {
            LOG.warn("关闭 z-olap 持久化失败: {}", e.getMessage());
        }
    }

    public Path directory() {
        return directory;
    }

    public boolean isInMemory() {
        return inMemory;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public String degradationReason() {
        return degradationReason;
    }
}
