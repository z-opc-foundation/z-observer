package com.zifang.z.observer.admin.web;

import com.zifang.util.json.JsonUtil;
import com.zifang.z.meta.api.annotation.BizApi;
import com.zifang.z.meta.api.annotation.BizField;
import com.zifang.z.meta.api.annotation.BizParam;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.core.model.LogEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP 日志写入面：接收 z-beat HTTP 输出 / z-etl HTTP 汇等发送的 LogBatch JSON。
 *
 * <p>支持三种请求体形态：LogBatch 对象（{@code {instanceId, events:[...]}}）、
 * 事件数组、单条事件对象。写入与采集帧 LOG_BATCH 走同一个 {@link LogStore}，
 * 写入面同样受管理面 bearer 鉴权保护。</p>
 */
@RestController
@RequestMapping("/api/logs")
public class LogIngestController {

    private final LogStore logStore;
    private final IngestQuota quota;

    public LogIngestController(LogStore logStore) {
        this(logStore, IngestQuota.unlimited());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public LogIngestController(LogStore logStore, IngestQuota quota) {
        this.logStore = logStore;
        this.quota = quota == null ? IngestQuota.unlimited() : quota;
    }

    @PostMapping("/ingest")
    @BizApi(summary = "ingest logs over HTTP", description = "", tags = { "z-observer" })
    public Map<String, Object> ingest(
            @RequestBody @BizParam(name = "body", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.BODY) String body) {
        if (body == null || body.trim().isEmpty()) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Object plain = JsonUtil.toPlainValue(JsonUtil.parse(body.trim()));
        List<LogEvent> events = new ArrayList<LogEvent>();
        if (plain instanceof List) {
            for (Object item : (List<?>) plain) {
                addEvent(events, item);
            }
        } else if (plain instanceof Map) {
            Map<?, ?> root = (Map<?, ?>) plain;
            Object ev = root.get("events");
            if (ev instanceof List) {
                for (Object item : (List<?>) ev) {
                    addEvent(events, item);
                }
            } else {
                addEvent(events, root);
            }
        } else {
            throw new IllegalArgumentException("请求体必须是 JSON 对象或数组");
        }
        quota.acquire(events.size());
        logStore.appendAll(events);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("accepted", events.size());
        return result;
    }

    private static void addEvent(List<LogEvent> out, Object item) {
        if (!(item instanceof Map)) {
            return;
        }
        Map<?, ?> m = (Map<?, ?>) item;
        Map<String, String> fields = new LinkedHashMap<String, String>();
        Object f = m.get("fields");
        if (f instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) f).entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                Object v = e.getValue();
                fields.put(String.valueOf(e.getKey()), v instanceof Map || v instanceof List
                        ? JsonUtil.toJson(v) : String.valueOf(v));
            }
        }
        long ts = asLong(m.get("timestampMillis"), 0L);
        if (ts == 0L) {
            ts = asLong(m.get("timestamp"), 0L);
        }
        if (ts == 0L) {
            ts = System.currentTimeMillis();
        }
        LogEvent.Builder b = LogEvent.builder()
                .timestampMillis(ts)
                .level(asString(m.get("level"), "INFO"))
                .logger(asString(m.get("logger"), null))
                .thread(asString(m.get("thread"), null))
                .message(asString(m.get("message"), ""))
                .fields(fields);
        String traceId = asString(m.get("traceId"), null);
        if (traceId != null) b.traceId(traceId);
        String spanId = asString(m.get("spanId"), null);
        if (spanId != null) b.spanId(spanId);
        out.add(b.build());
    }

    private static String asString(Object v, String fallback) {
        return v == null ? fallback : String.valueOf(v);
    }

    private static long asLong(Object v, long fallback) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v == null) return fallback;
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
