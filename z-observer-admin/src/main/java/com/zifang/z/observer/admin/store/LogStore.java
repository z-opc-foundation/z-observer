package com.zifang.z.observer.admin.store;

import com.zifang.z.observer.core.model.LogEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 日志存储：环形保留 + 倒排检索。
 *
 * <p><b>两条独立的淘汰线。</b> 按条数淘汰管住内存占用（一条日志几 KB，条数是内存的
 * 直接线性因子）；按保留时长淘汰管住「查最近一小时」这个语义 —— 只按条数的话，
 * 低流量服务会被一场历史洪峰挤掉，昨天的故障现场查不到了。
 *
 * <p><b>淘汰是可见的。</b> 静默淘汰等于静默丢数据：用户查不到旧日志时不会想到
 * 「哦它被淘汰了」，只会以为系统没收到那条日志。所以淘汰数一直暴露在
 * {@link #evictedCount()}，并由收端暴露成指标。
 */
public final class LogStore {

    private static final Logger LOG = LogManager.getLogger(LogStore.class);

    public static final int DEFAULT_MAX_DOCS = 200_000;
    public static final long DEFAULT_RETENTION_MILLIS = 24 * 60 * 60 * 1000L;

    private final int maxDocs;
    private final long retentionMillis;
    private final InvertedIndex index = new InvertedIndex();
    private final StorePersistence<LogEvent> persistence;
    private final AtomicLong persistenceFailures = new AtomicLong();

    /** 环形缓冲：docId 单调递增，物理槽位取模。 */
    private LogEvent[] ring;
    /** 下一个要分配的 docId。 */
    private long nextDocId;
    /** 当前最老的存活 docId。 */
    private long startDocId;
    private int size;

    /** 见到的最大事件时间戳，作为保留时长的参考点。 */
    private long newestSeenMillis;

    private final AtomicLong evicted = new AtomicLong();

    public LogStore() {
        this(DEFAULT_MAX_DOCS, DEFAULT_RETENTION_MILLIS);
    }

    public LogStore(int maxDocs, long retentionMillis) {
        this(maxDocs, retentionMillis, null);
    }

    /**
     * 带持久化的构造器。启动时把持久化记录回放进内存环形缓冲与倒排索引；
     * 回放本身不再写盘，避免重启后重复追加。
     */
    public LogStore(int maxDocs, long retentionMillis, StorePersistence<LogEvent> persistence) {
        if (maxDocs <= 0) {
            throw new IllegalArgumentException("maxDocs 必须为正: " + maxDocs);
        }
        if (retentionMillis <= 0) {
            throw new IllegalArgumentException("retentionMillis 必须为正: " + retentionMillis);
        }
        this.maxDocs = maxDocs;
        this.retentionMillis = retentionMillis;
        this.ring = new LogEvent[Math.min(maxDocs, 1024)];
        this.persistence = persistence;
        if (persistence != null) {
            try {
                for (LogEvent e : persistence.loadAll()) {
                    if (e != null) {
                        appendInternal(e, false);
                    }
                }
            } catch (RuntimeException ex) {
                persistenceFailures.incrementAndGet();
                LOG.warn("日志持久化回放失败，以内存模式继续: {}", ex.getMessage());
            }
        }
    }

    /** 写入一条，返回它的 docId。持久化失败只计数，不打断写入主流程。 */
    public synchronized long append(LogEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("event 不能为 null");
        }
        return appendInternal(event, true);
    }

    private long appendInternal(LogEvent event, boolean persist) {
        if (nextDocId - startDocId >= ring.length) {
            if (ring.length < maxDocs) {
                grow();
            } else {
                // 环形回绕：马上要写的槽位正是最老那条的位置。必须先把它从索引里摘掉，
                // 否则索引还留着一条已经查不出来的文档号，倒排结果里会出现空洞，
                // 而 size 也会跟着虚涨到 maxDocs 之上、淘汰逻辑再也停不下来。
                dropOldest();
            }
        }
        long docId = nextDocId++;
        ring[(int) (docId % ring.length)] = event;
        size++;
        index.add(docId, termsOf(event));

        long ts = event.timestampMillis() > 0
                ? event.timestampMillis() : System.currentTimeMillis();
        if (ts > newestSeenMillis) {
            newestSeenMillis = ts;
        }
        evictByAge();
        if (persist && persistence != null) {
            try {
                persistence.append(event);
            } catch (RuntimeException ex) {
                persistenceFailures.incrementAndGet();
                LOG.warn("日志持久化写入失败（内存中仍保留）: {}", ex.getMessage());
            }
        }
        return docId;
    }

    public synchronized void appendAll(List<LogEvent> events) {
        if (events != null) {
            for (LogEvent e : events) {
                append(e);
            }
        }
    }

    private void grow() {
        int newCap = Math.min(maxDocs, ring.length * 2);
        LogEvent[] grown = new LogEvent[newCap];
        for (long id = startDocId; id < nextDocId; id++) {
            grown[(int) (id % newCap)] = ring[(int) (id % ring.length)];
        }
        ring = grown;
    }

    private void dropOldest() {
        int slot = (int) (startDocId % ring.length);
        if (ring[slot] != null) {
            ring[slot] = null;
            size--;
            evicted.incrementAndGet();
        }
        index.remove(startDocId);
        startDocId++;
    }

    /**
     * 按保留时长淘汰。
     *
     * <p>参考点是「见过的最新事件时间」而不是墙钟：新上报的日志带的是业务侧的时钟，
     * 拿墙钟判会把「客户端时钟慢」的日志立刻判成过期。
     */
    private void evictByAge() {
        if (newestSeenMillis <= 0) {
            return;
        }
        long cutoff = newestSeenMillis - retentionMillis;
        while (size > 0) {
            LogEvent oldest = ring[(int) (startDocId % ring.length)];
            if (oldest == null) {
                return;
            }
            long ts = oldest.timestampMillis();
            if (ts <= 0 || ts >= cutoff) {
                return;
            }
            dropOldest();
        }
    }

    /** 一条日志进索引的词元：message 走分词，其余字段与 MDC 走精确。 */
    private static List<String> termsOf(LogEvent event) {
        List<String> terms = new ArrayList<String>(Analyzer.tokenize(event.message()));
        addExact(terms, "level", event.level());
        addExact(terms, "logger", event.logger());
        addExact(terms, "thread", event.thread());
        addExact(terms, "traceId", event.traceId());
        addExact(terms, "spanId", event.spanId());
        for (Map.Entry<String, String> e : event.fields().entrySet()) {
            addExact(terms, "field." + e.getKey(), e.getValue());
        }
        return terms;
    }

    private static void addExact(List<String> terms, String field, String value) {
        if (value != null && !value.isEmpty()) {
            terms.add(InvertedIndex.EXACT + field + InvertedIndex.EXACT + value);
        }
    }

    /** 检索。text 为空表示不按全文过滤，只按其余条件。 */
    public synchronized List<LogEvent> search(LogQuery query) {
        Set<Long> candidates = null;
        if (query.text() != null && !query.text().trim().isEmpty()) {
            List<String> terms = Analyzer.tokenize(query.text());
            if (terms.isEmpty()) {
                return Collections.emptyList();
            }
            candidates = new HashSet<Long>(index.search(terms));
        }

        List<LogEvent> out = new ArrayList<LogEvent>();
        for (long id = startDocId; id < nextDocId; id++) {
            if (candidates != null && !candidates.contains(Long.valueOf(id))) {
                continue;
            }
            LogEvent e = ring[(int) (id % ring.length)];
            if (e != null && query.matches(e)) {
                out.add(e);
            }
        }
        // 默认按时间倒序：值班看的是最新发生了什么，不是一小时前的第一条。
        Collections.sort(out, BY_TIME_DESC);
        if (out.size() > query.limit()) {
            return new ArrayList<LogEvent>(out.subList(0, query.limit()));
        }
        return out;
    }

    /** 命中检索条件的全部事件（不分页/不排序，Histogram 与字段统计用）。 */
    public synchronized List<LogEvent> searchAll(LogQuery query) {
        Set<Long> candidates = null;
        if (query.text() != null && !query.text().trim().isEmpty()) {
            List<String> terms = Analyzer.tokenize(query.text());
            if (terms.isEmpty()) {
                return Collections.emptyList();
            }
            candidates = new HashSet<Long>(index.search(terms));
        }
        List<LogEvent> out = new ArrayList<LogEvent>();
        for (long id = startDocId; id < nextDocId; id++) {
            if (candidates != null && !candidates.contains(Long.valueOf(id))) {
                continue;
            }
            LogEvent e = ring[(int) (id % ring.length)];
            if (e != null && query.matches(e)) {
                out.add(e);
            }
        }
        return out;
    }

    /** 时间直方图：按 intervalMillis 分桶，返回按时间升序的非空桶（含各级别计数）。 */
    public synchronized List<Map<String, Object>> histogram(LogQuery query, long intervalMillis) {
        if (intervalMillis <= 0) {
            throw new IllegalArgumentException("interval 必须为正: " + intervalMillis);
        }
        List<LogEvent> events = searchAll(query);
        java.util.TreeMap<Long, long[]> buckets = new java.util.TreeMap<Long, long[]>();
        List<String> levels = new ArrayList<String>();
        for (LogEvent e : events) {
            long ts = e.timestampMillis() > 0 ? e.timestampMillis() : 0L;
            long start = (ts / intervalMillis) * intervalMillis;
            // 时间戳为 0 的事件归入首桶（查询 from=0 时仍可见）
            if (ts == 0 && query.fromMillis() > 0) {
                start = (query.fromMillis() / intervalMillis) * intervalMillis;
            }
            long[] counts = buckets.get(Long.valueOf(start));
            if (counts == null) {
                counts = new long[1 + 16];
                buckets.put(Long.valueOf(start), counts);
            }
            counts[0]++;
            String level = e.level() == null ? "" : e.level().toUpperCase();
            int idx = levels.indexOf(level);
            if (idx < 0) {
                if (levels.size() < 16) {
                    levels.add(level);
                    idx = levels.size() - 1;
                } else {
                    idx = 16;
                }
            }
            if (idx < 16) {
                counts[1 + idx]++;
            }
        }
        List<String> includedLevels = new ArrayList<String>();
        for (int i = 0; i < levels.size() && i < 16; i++) {
            includedLevels.add(levels.get(i));
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map.Entry<Long, long[]> e : buckets.entrySet()) {
            long start = e.getKey().longValue();
            Map<String, Object> bucket = new java.util.LinkedHashMap<String, Object>();
            bucket.put("start", Long.valueOf(start));
            bucket.put("end", Long.valueOf(start + intervalMillis));
            bucket.put("count", Long.valueOf(e.getValue()[0]));
            Map<String, Object> byLevel = new java.util.LinkedHashMap<String, Object>();
            for (int i = 0; i < includedLevels.size(); i++) {
                if (e.getValue()[1 + i] > 0) {
                    byLevel.put(includedLevels.get(i), Long.valueOf(e.getValue()[1 + i]));
                }
            }
            bucket.put("byLevel", byLevel);
            out.add(bucket);
        }
        return out;
    }

    /** 字段统计：命中事件里各字段出现次数与 Top 值分布（Discover 侧栏用）。 */
    public synchronized Map<String, Object> fieldStats(LogQuery query, int maxFields, int maxValues) {
        int fieldLimit = Math.max(1, Math.min(200, maxFields));
        int valueLimit = Math.max(1, Math.min(100, maxValues));
        List<LogEvent> events = searchAll(query);
        Map<String, Map<String, Long>> fieldValues = new java.util.LinkedHashMap<String, Map<String, Long>>();
        Map<String, Long> fieldCounts = new java.util.LinkedHashMap<String, Long>();
        for (LogEvent e : events) {
            countValue(fieldValues, fieldCounts, "level", e.level());
            countValue(fieldValues, fieldCounts, "logger", e.logger());
            countValue(fieldValues, fieldCounts, "thread", e.thread());
            countValue(fieldValues, fieldCounts, "traceId", e.traceId());
            for (Map.Entry<String, String> f : e.fields().entrySet()) {
                if (f.getKey() == null) continue;
                countValue(fieldValues, fieldCounts, "field." + f.getKey(), f.getValue());
            }
        }
        List<Map.Entry<String, Long>> ordered = new ArrayList<Map.Entry<String, Long>>(
                fieldCounts.entrySet());
        Collections.sort(ordered, new Comparator<Map.Entry<String, Long>>() {
            @Override
            public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return b.getValue().compareTo(a.getValue());
            }
        });
        List<Map<String, Object>> fields = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, Long> fe : ordered) {
            if (fields.size() >= fieldLimit) break;
            Map<String, Long> values = fieldValues.get(fe.getKey());
            List<Map.Entry<String, Long>> valList = new ArrayList<Map.Entry<String, Long>>(
                    values.entrySet());
            Collections.sort(valList, new Comparator<Map.Entry<String, Long>>() {
                @Override
                public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                    return b.getValue().compareTo(a.getValue());
                }
            });
            List<Map<String, Object>> topValues = new ArrayList<Map<String, Object>>();
            for (Map.Entry<String, Long> ve : valList) {
                if (topValues.size() >= valueLimit) break;
                Map<String, Object> item = new java.util.LinkedHashMap<String, Object>();
                item.put("value", ve.getKey());
                item.put("count", ve.getValue());
                topValues.add(item);
            }
            Map<String, Object> field = new java.util.LinkedHashMap<String, Object>();
            field.put("name", fe.getKey());
            field.put("count", fe.getValue());
            field.put("values", topValues);
            fields.add(field);
        }
        Map<String, Object> result = new java.util.LinkedHashMap<String, Object>();
        result.put("total", Long.valueOf(events.size()));
        result.put("fields", fields);
        return result;
    }

    private static void countValue(Map<String, Map<String, Long>> fieldValues,
                                   Map<String, Long> fieldCounts, String field, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        Long c = fieldCounts.get(field);
        fieldCounts.put(field, Long.valueOf(c == null ? 1L : c.longValue() + 1L));
        Map<String, Long> values = fieldValues.get(field);
        if (values == null) {
            values = new java.util.LinkedHashMap<String, Long>();
            fieldValues.put(field, values);
        }
        Long vc = values.get(value);
        values.put(value, Long.valueOf(vc == null ? 1L : vc.longValue() + 1L));
    }

    public synchronized long evictedCount() {
        return evicted.get();
    }

    public synchronized int size() {
        return size;
    }

    /** 持久化失败累计次数（含回放失败一次）。 */
    public long persistenceFailureCount() {
        return persistenceFailures.get();
    }

    public boolean hasPersistence() {
        return persistence != null;
    }

    /** 关闭持久化资源（内存存储本身不受影响）。 */
    public synchronized void close() {
        if (persistence != null) {
            try {
                persistence.close();
            } catch (RuntimeException ex) {
                persistenceFailures.incrementAndGet();
                LOG.warn("关闭日志持久化失败: {}", ex.getMessage());
            }
        }
    }

    private static final Comparator<LogEvent> BY_TIME_DESC = new Comparator<LogEvent>() {
        @Override
        public int compare(LogEvent a, LogEvent b) {
            long x = a.timestampMillis();
            long y = b.timestampMillis();
            return x == y ? 0 : (x > y ? -1 : 1);
        }
    };
}
