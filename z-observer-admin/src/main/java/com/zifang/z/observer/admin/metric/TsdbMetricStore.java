package com.zifang.z.observer.admin.metric;

import com.zifang.z.tsdb.Tsdb;
import com.zifang.z.tsdb.WritePoint;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自研时序库（z-tsdb）的收端封装。
 *
 * <p>两种形态：
 * <ul>
 *   <li><b>目录持久化</b>：{@link Tsdb#open(Path, long)}，WAL + 段文件，重启可恢复；</li>
 *   <li><b>内存模式</b>：{@link Tsdb#inMemory(long)}，不落盘，用于降级与测试。</li>
 * </ul>
 *
 * <p><b>目录不可写时自动回退内存模式</b>（{@link #isDegraded()} 暴露降级状态与原因），
 * 且写入失败只计数不抛出 —— 指标落库失败不能拖垮采集与帧分派主流程。
 */
public final class TsdbMetricStore implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger(TsdbMetricStore.class);

    public static final String VALUE_FIELD = "value";

    private final Tsdb tsdb;
    private final Path directory;
    private final boolean inMemory;
    private final boolean degraded;
    private final String degradationReason;

    private final AtomicLong writeBatches = new AtomicLong();
    private final AtomicLong writeFailures = new AtomicLong();
    private final AtomicLong pointsWritten = new AtomicLong();
    private volatile String lastWriteError;

    private TsdbMetricStore(Tsdb tsdb, Path directory, boolean inMemory,
                            boolean degraded, String degradationReason) {
        this.tsdb = tsdb;
        this.directory = directory;
        this.inMemory = inMemory;
        this.degraded = degraded;
        this.degradationReason = degradationReason;
    }

    /** 打开目录持久化时序库；目录不可初始化时自动回退内存模式。 */
    public static TsdbMetricStore open(Path dir, long partitionMillis) {
        long partition = partitionMillis > 0 ? partitionMillis : Tsdb.DEFAULT_PARTITION_MILLIS;
        if (dir == null) {
            return inMemory(partition);
        }
        try {
            Tsdb opened = Tsdb.open(dir, partition);
            return new TsdbMetricStore(opened, dir, false, false, null);
        } catch (Throwable e) {
            String reason = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.warn("时序库目录不可用，回退内存模式: dir={} 原因={}", dir, reason);
            try {
                return new TsdbMetricStore(Tsdb.inMemory(partition), dir, true, true, reason);
            } catch (RuntimeException fatal) {
                throw new IllegalStateException("时序库内存回退也失败: " + fatal.getMessage(), fatal);
            }
        }
    }

    /** 打开目录持久化时序库（字符串目录）。 */
    public static TsdbMetricStore open(String dir, long partitionMillis) {
        if (dir == null || dir.trim().isEmpty()) {
            return inMemory(partitionMillis);
        }
        return open(Paths.get(dir.trim()), partitionMillis);
    }

    /** 内存模式。 */
    public static TsdbMetricStore inMemory(long partitionMillis) {
        long partition = partitionMillis > 0 ? partitionMillis : Tsdb.DEFAULT_PARTITION_MILLIS;
        return new TsdbMetricStore(Tsdb.inMemory(partition), null, true, false, null);
    }

    /** 按配置打开：in-memory=true 或目录为空则内存模式，否则目录持久化（失败回退内存）。 */
    public static TsdbMetricStore openConfigured(String dir, boolean inMemory, long partitionMillis) {
        if (inMemory || dir == null || dir.trim().isEmpty()) {
            return inMemory(partitionMillis);
        }
        return open(dir, partitionMillis);
    }

    /** 批量写入点。失败只计数返回 false，不抛出。 */
    public boolean writeBatch(List<WritePoint> batch) {
        if (batch == null || batch.isEmpty()) {
            return true;
        }
        try {
            tsdb.writeBatch(batch);
            writeBatches.incrementAndGet();
            pointsWritten.addAndGet(batch.size());
            return true;
        } catch (RuntimeException e) {
            writeFailures.incrementAndGet();
            lastWriteError = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.warn("时序库写入失败（已丢弃本批 {} 点）: {}", Integer.valueOf(batch.size()),
                    lastWriteError);
            return false;
        }
    }

    /** 写一个点（field=value）。失败只计数返回 false。 */
    public boolean write(String measurement, long timestamp, Map<String, String> tags,
                         Map<String, Object> fields) {
        if (measurement == null || measurement.trim().isEmpty()) {
            return false;
        }
        try {
            WritePoint point = new WritePoint(measurement.trim(), timestamp, tags, fields);
            return writeBatch(java.util.Collections.singletonList(point));
        } catch (RuntimeException e) {
            writeFailures.incrementAndGet();
            lastWriteError = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.warn("时序库写入点构造失败: {}", lastWriteError);
            return false;
        }
    }

    /** 写一个数值样本（measurement + tags + value）。 */
    public boolean writeSample(String measurement, long timestamp, Map<String, String> tags,
                               double value) {
        Map<String, Object> fields = new LinkedHashMap<String, Object>();
        fields.put(VALUE_FIELD, Double.valueOf(value));
        return write(measurement, timestamp, tags, fields);
    }

    /** 刷盘（内存模式为空操作）。 */
    public void flush() {
        try {
            tsdb.flush();
        } catch (RuntimeException e) {
            LOG.warn("时序库刷盘失败: {}", e.getMessage());
        }
    }

    @Override
    public void close() {
        try {
            tsdb.close();
        } catch (RuntimeException e) {
            LOG.warn("关闭时序库失败: {}", e.getMessage());
        }
    }

    /** 底层 Tsdb（查询实现直接用其 query/queryRaw）。 */
    public Tsdb tsdb() {
        return tsdb;
    }

    public Path directory() {
        return directory;
    }

    /** 当前是否运行在内存模式（配置要求内存，或目录不可写降级）。 */
    public boolean isInMemory() {
        return inMemory;
    }

    /** 是否因目录不可用而回退到内存模式。 */
    public boolean isDegraded() {
        return degraded;
    }

    public String degradationReason() {
        return degradationReason;
    }

    public long writeBatchCount() {
        return writeBatches.get();
    }

    public long writeFailureCount() {
        return writeFailures.get();
    }

    public long pointsWritten() {
        return pointsWritten.get();
    }

    public String lastWriteError() {
        return lastWriteError;
    }
}
