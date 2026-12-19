package com.zifang.z.observer.admin.web;

import com.zifang.z.meta.api.annotation.BizApi;
import com.zifang.z.meta.api.annotation.BizField;
import com.zifang.z.meta.api.annotation.BizParam;
import com.zifang.z.observer.admin.store.LogQuery;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.core.model.LogEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 日志检索。
 *
 * <p>所有 API 都在 {@code /api/} 前缀下 —— 与 SPA 路由彻底隔开。
 * 用 {@code /logs} 这种裸路径的话，前端路由到 {@code /logs} 刷新时拿到的
 * 是这段 JSON 而不是页面。
 */
@RestController
@RequestMapping("/api/logs")
public class LogQueryController {

    private final LogStore logStore;

    public LogQueryController(LogStore logStore) {
        this.logStore = logStore;
    }

    @GetMapping
    @BizApi(summary = "search", description = "", tags = { "z-observer" })
    public List<LogEvent> search(@RequestParam(value = "q", required = false) @BizParam(name = "q", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String text,
                                 @RequestParam(value = "level", required = false)
                                 @BizParam(name = "level", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String level,
                                 @RequestParam(value = "logger", required = false)
                                 @BizParam(name = "logger", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String logger,
                                 @RequestParam(value = "traceId", required = false)
                                 @BizParam(name = "traceId", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String traceId,
                                 @RequestParam(value = "field", required = false)
                                 @BizParam(name = "field", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String field,
                                 @RequestParam(value = "from", required = false)
                                 @BizParam(name = "from", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long from,
                                 @RequestParam(value = "to", required = false)
                                 @BizParam(name = "to", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long to,
                                 @RequestParam(value = "limit", required = false,
                                                 defaultValue = "100") @BizParam(name = "limit", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) int limit) {
        return logStore.search(builder(text, level, logger, traceId, field, from, to).limit(limit).build());
    }

    /** Discover 时间直方图：按 interval 毫秒分桶返回非空桶。 */
    @GetMapping("/histogram")
    @BizApi(summary = "log histogram", description = "", tags = { "z-observer" })
    public List<Map<String, Object>> histogram(@RequestParam(value = "q", required = false) @BizParam(name = "q", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String text,
                                               @RequestParam(value = "level", required = false)
                                               @BizParam(name = "level", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String level,
                                               @RequestParam(value = "logger", required = false)
                                               @BizParam(name = "logger", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String logger,
                                               @RequestParam(value = "traceId", required = false)
                                               @BizParam(name = "traceId", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String traceId,
                                               @RequestParam(value = "field", required = false)
                                               @BizParam(name = "field", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String field,
                                               @RequestParam(value = "from", required = false)
                                               @BizParam(name = "from", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long from,
                                               @RequestParam(value = "to", required = false)
                                               @BizParam(name = "to", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long to,
                                               @RequestParam(value = "interval", required = false, defaultValue = "60000")
                                               @BizParam(name = "interval", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) long interval) {
        return logStore.histogram(builder(text, level, logger, traceId, field, from, to).limit(1).build(),
                interval);
    }

    /** Discover 字段侧栏：命中事件里的字段 Top 值统计。 */
    @GetMapping("/fields")
    @BizApi(summary = "log field stats", description = "", tags = { "z-observer" })
    public Map<String, Object> fields(@RequestParam(value = "q", required = false) @BizParam(name = "q", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String text,
                                      @RequestParam(value = "level", required = false)
                                      @BizParam(name = "level", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String level,
                                      @RequestParam(value = "logger", required = false)
                                      @BizParam(name = "logger", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String logger,
                                      @RequestParam(value = "traceId", required = false)
                                      @BizParam(name = "traceId", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String traceId,
                                      @RequestParam(value = "field", required = false)
                                      @BizParam(name = "field", type = BizField.FieldType.STRING, description = "", position = BizParam.Position.QUERY) String field,
                                      @RequestParam(value = "from", required = false)
                                      @BizParam(name = "from", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long from,
                                      @RequestParam(value = "to", required = false)
                                      @BizParam(name = "to", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) Long to,
                                      @RequestParam(value = "maxFields", required = false, defaultValue = "20")
                                      @BizParam(name = "maxFields", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) int maxFields,
                                      @RequestParam(value = "maxValues", required = false, defaultValue = "10")
                                      @BizParam(name = "maxValues", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) int maxValues) {
        return logStore.fieldStats(builder(text, level, logger, traceId, field, from, to).limit(1).build(),
                maxFields, maxValues);
    }

    /** 存储自身的健康度：淘汰了多少条。查不到旧日志时先看这里。 */
    @GetMapping("/status")
    @BizApi(summary = "存储自身的健康度：淘汰了多少条。查不到旧日志时先看这里", description = "存储自身的健康度：淘汰了多少条。查不到旧日志时先看这里。", tags = { "z-observer" })
    public Map<String, Object> status() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
        m.put("liveLogs", Integer.valueOf(logStore.size()));
        m.put("evictedLogs", Long.valueOf(logStore.evictedCount()));
        return m;
    }

    private static LogQuery.Builder builder(String text, String level, String logger, String traceId,
                                            String field, Long from, Long to) {
        LogQuery.Builder b = LogQuery.builder()
                .text(text).level(level).logger(logger).traceId(traceId)
                .fromMillis(from == null ? 0 : from.longValue())
                .toMillis(to == null ? 0 : to.longValue());
        if (field != null && !field.isEmpty()) {
            int eq = field.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("field 参数格式应为 k=v: " + field);
            }
            b.field(field.substring(0, eq), field.substring(eq + 1));
        }
        return b;
    }
}
