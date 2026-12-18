package com.zifang.z.observer.admin.collect;

import com.zifang.util.json.JsonUtil;
import com.zifang.z.observer.admin.metric.TsdbMetricStore;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.admin.store.TraceStore;
import com.zifang.z.observer.core.model.LogBatch;
import com.zifang.z.observer.core.model.SpanBatch;
import com.zifang.z.observer.core.protocol.Frame;
import com.zifang.z.observer.core.protocol.FrameCodec;
import com.zifang.z.tsdb.WritePoint;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 收端分派：解码一帧、按 type 落进对应的存储。
 *
 * <p><b>坏帧计数而不是静默丢。</b> 协议不兼容、SDK 版本错位、时钟漂移导致的坏帧，
 * 全都表现为「收端数据比预期少」，而少在哪一步只有计数能说清。
 *
 * <p><b>单帧失败不拖垮连接。</b> 一帧解码失败只丢这一帧并计数；只有分帧层出错
 * （magic 不符、长度越界，那已经不是「某一帧有问题」而是「字节流不可信」）
 * 才断连 —— 断连由 {@link FrameDecoder} 抛异常触发。
 */
public final class FrameDispatcher {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final LogStore logStore;
    private final TraceStore traceStore;
    private final HeartbeatTracker heartbeats;
    private final TsdbMetricStore metricStore;

    private final AtomicLong received = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong logEvents = new AtomicLong();
    private final AtomicLong spans = new AtomicLong();
    private final AtomicLong metricBatches = new AtomicLong();
    private final AtomicLong metricSamples = new AtomicLong();

    public FrameDispatcher(LogStore logStore, TraceStore traceStore, HeartbeatTracker heartbeats) {
        this(logStore, traceStore, heartbeats, null);
    }

    /** 带时序库的构造器：METRIC_BATCH 帧写入 z-tsdb；不传则维持原行为（拒绝）。 */
    public FrameDispatcher(LogStore logStore, TraceStore traceStore, HeartbeatTracker heartbeats,
                           TsdbMetricStore metricStore) {
        if (logStore == null || traceStore == null || heartbeats == null) {
            throw new IllegalArgumentException("存储与心跳不能为 null");
        }
        this.logStore = logStore;
        this.traceStore = traceStore;
        this.heartbeats = heartbeats;
        this.metricStore = metricStore;
    }

    /** 处理一帧（整帧字节，含头）。返回是否成功解码。 */
    public boolean dispatch(byte[] raw) {
        received.incrementAndGet();
        Frame frame;
        try {
            frame = FrameCodec.decode(raw);
        } catch (RuntimeException e) {
            rejected.incrementAndGet();
            return false;
        }
        try {
            String body = new String(frame.body(), UTF8);
            switch (frame.type()) {
                case LOG_BATCH:
                    logStore.appendAll(JsonUtil.fromJson(body, LogBatch.class).events());
                    logEvents.incrementAndGet();
                    return true;
                case SPAN_BATCH:
                    traceStore.appendAll(JsonUtil.fromJson(body, SpanBatch.class).spans());
                    spans.incrementAndGet();
                    return true;
                case HEARTBEAT:
                    heartbeats.beat(frame.body());
                    return true;
                case METRIC_BATCH:
                    // push 边车（D1）的指标批次：解码后写入自研时序库。
                    // 未装配时序库时仍按原行为拒绝并计数。
                    if (metricStore == null) {
                        rejected.incrementAndGet();
                        return false;
                    }
                    List<WritePoint> points = decodeMetricBatch(body, System.currentTimeMillis());
                    metricStore.writeBatch(points);
                    metricBatches.incrementAndGet();
                    metricSamples.addAndGet(points.size());
                    return true;
                default:
                    rejected.incrementAndGet();
                    return false;
            }
        } catch (Exception e) {
            // body 结构对不上（两侧版本错位）也算坏帧，同样计数。
            rejected.incrementAndGet();
            return false;
        }
    }

    public long receivedCount() {
        return received.get();
    }

    public long rejectedCount() {
        return rejected.get();
    }

    public long logBatchCount() {
        return logEvents.get();
    }

    public long spanBatchCount() {
        return spans.get();
    }

    public long metricBatchCount() {
        return metricBatches.get();
    }

    public long metricSampleCount() {
        return metricSamples.get();
    }

    /**
     * 解码 METRIC_BATCH JSON（{@code instanceId + samples[]}）。兼容 Labels 以
     * {@code {"values":{...}}} 或直接 map 两种序列化形态。
     */
    @SuppressWarnings("unchecked")
    private static List<WritePoint> decodeMetricBatch(String body, long nowMillis) {
        Object parsed = JsonUtil.toPlainValue(JsonUtil.parse(body));
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("METRIC_BATCH 不是 JSON 对象");
        }
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object samplesObj = root.get("samples");
        if (!(samplesObj instanceof List)) {
            throw new IllegalArgumentException("METRIC_BATCH 缺少 samples 数组");
        }
        String instanceId = root.get("instanceId") == null
                ? "" : String.valueOf(root.get("instanceId"));
        List<WritePoint> out = new ArrayList<WritePoint>();
        for (Object item : (List<Object>) samplesObj) {
            if (!(item instanceof Map)) {
                throw new IllegalArgumentException("samples 元素不是对象");
            }
            Map<String, Object> sample = (Map<String, Object>) item;
            Object nameObj = sample.get("name");
            if (nameObj == null || String.valueOf(nameObj).trim().isEmpty()) {
                throw new IllegalArgumentException("metric sample 缺少 name");
            }
            Object valueObj = sample.get("value");
            if (!(valueObj instanceof Number)) {
                throw new IllegalArgumentException("metric sample value 不是数值: " + nameObj);
            }
            double value = ((Number) valueObj).doubleValue();
            long ts = nowMillis;
            Object tsObj = sample.get("timestampMillis");
            if (tsObj instanceof Number && ((Number) tsObj).longValue() > 0) {
                ts = ((Number) tsObj).longValue();
            }
            Map<String, String> tags = decodeLabels(sample.get("labels"));
            if (!instanceId.isEmpty()) {
                tags.putIfAbsent("instance", instanceId);
            }
            out.add(new WritePoint(String.valueOf(nameObj).trim(), ts, tags,
                    java.util.Collections.<String, Object>singletonMap(
                            TsdbMetricStore.VALUE_FIELD, Double.valueOf(value))));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> decodeLabels(Object labelsObj) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (!(labelsObj instanceof Map)) {
            return out;
        }
        Map<String, Object> labels = (Map<String, Object>) labelsObj;
        Object nested = labels.get("values");
        if (nested instanceof Map && labels.size() == 1) {
            labels = (Map<String, Object>) nested;
        }
        for (Map.Entry<String, Object> e : labels.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                out.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        return out;
    }
}
