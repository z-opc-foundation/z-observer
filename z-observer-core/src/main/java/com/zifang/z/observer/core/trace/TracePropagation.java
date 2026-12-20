package com.zifang.z.observer.core.trace;

import com.zifang.util.core.gray.GrayContext;
import com.zifang.util.core.trace.TraceContextHolder;
import com.zifang.util.core.trace.TraceIds;

import java.util.Map;
import java.util.function.BiConsumer;

/**
 * W3C {@code traceparent} 与灰度标签的入站/出站传播。
 *
 * <p>入站把上游头绑定到 z-util {@link TraceContextHolder} 与 {@link GrayContext}
 * （同时写入 MDC），出站把当前上下文回填到请求头；两侧用同一套 32 hex traceId / 16 hex spanId
 * 口径，链路才能在网关与服务边界连续，日志才能按 traceId 串起来。</p>
 */
public final class TracePropagation {

    public static final String TRACEPARENT_HEADER = "traceparent";
    public static final String GRAY_TAG_HEADER = "X-Gray-Tag";

    public static final String MDC_TRACE_ID = TraceContextHolder.MDC_TRACE_ID;
    public static final String MDC_SPAN_ID = TraceContextHolder.MDC_SPAN_ID;
    public static final String MDC_GRAY_TAG = GrayContext.MDC_KEY;

    private TracePropagation() {
    }

    /** 入站上下文：上游 traceId + 远端父 spanId + 本段新 spanId。实现 AutoCloseable 恢复/清理线程上下文。 */
    public static final class Inbound implements AutoCloseable {
        private final String traceId;
        private final String spanId;
        private final String parentSpanId;
        private final String traceparent;
        private final com.zifang.util.core.trace.TraceContext previousTrace;
        private final String previousGrayTag;
        private boolean closed;

        Inbound(String traceId, String spanId, String parentSpanId, String traceparent,
                com.zifang.util.core.trace.TraceContext previousTrace, String previousGrayTag) {
            this.traceId = traceId;
            this.spanId = spanId;
            this.parentSpanId = parentSpanId;
            this.traceparent = traceparent;
            this.previousTrace = previousTrace;
            this.previousGrayTag = previousGrayTag;
        }

        public String traceId() {
            return traceId;
        }

        public String spanId() {
            return spanId;
        }

        public String parentSpanId() {
            return parentSpanId;
        }

        public String traceparent() {
            return traceparent;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previousTrace != null) {
                TraceContextHolder.startWith(previousTrace);
            } else {
                TraceContextHolder.stop();
            }
            if (previousGrayTag != null && !previousGrayTag.isEmpty()) {
                GrayContext.set(previousGrayTag);
            } else {
                GrayContext.clear();
            }
        }
    }

    /** 大小写不敏感取头（servlet 头名不区分大小写，Map 形态不一定）。 */
    public static String header(Map<String, String> headers, String name) {
        if (headers == null || name == null) {
            return null;
        }
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * 入站：解析 W3C traceparent 并绑定当前线程上下文。
     * 合法头继承 traceId 并以上游 spanId 为父；缺失/非法则新建 32 hex traceId（根 span）。
     */
    public static Inbound begin(String traceparentHeader, String grayTag) {
        com.zifang.util.core.trace.TraceContext parsed = TraceIds.parseTraceparent(traceparentHeader);
        String traceId = parsed != null ? parsed.traceId() : TraceIds.newTraceId();
        String remoteParent = parsed != null ? parsed.parentSpanId() : null;
        if (isAllZero(remoteParent)) {
            remoteParent = null;
        }
        String spanId = TraceIds.newSpanId();
        com.zifang.util.core.trace.TraceContext previousTrace = TraceContextHolder.current();
        String previousGray = GrayContext.current();

        com.zifang.util.core.trace.TraceContext local =
                new com.zifang.util.core.trace.TraceContext(traceId, spanId, remoteParent);
        TraceContextHolder.startWith(local);
        GrayContext.set(grayTag);
        return new Inbound(traceId, spanId, remoteParent, TraceIds.formatTraceparent(local),
                previousTrace, previousGray);
    }

    /** 当前线程应向下游透传的 traceparent；无上下文返回 null。 */
    public static String currentTraceparent() {
        com.zifang.util.core.trace.TraceContext ctx = TraceContextHolder.current();
        if (ctx != null) {
            return TraceIds.formatTraceparent(ctx);
        }
        Span span = TraceContext.current();
        if (span != null && span.traceId() != null && span.traceId().length() == 32) {
            return "00-" + span.traceId() + "-" + span.spanId() + "-01";
        }
        return null;
    }

    /** 以当前线程上下文调用 setter 写入出站头（同步 HTTP 客户端/协议头均可复用）。 */
    public static void injectHeaders(BiConsumer<String, String> setter) {
        if (setter == null) {
            return;
        }
        String traceparent = currentTraceparent();
        if (traceparent != null && !traceparent.isEmpty()) {
            setter.accept(TRACEPARENT_HEADER, traceparent);
        }
        String gray = GrayContext.current();
        if (gray != null && !gray.isEmpty()) {
            setter.accept(GRAY_TAG_HEADER, gray);
        }
    }

    /** 把当前线程上下文写入 outbound map（覆盖同名旧值）。 */
    public static void injectHeaders(Map<String, String> headers) {
        if (headers == null) {
            return;
        }
        injectHeaders(headers::put);
    }

    private static boolean isAllZero(String s) {
        if (s == null || s.isEmpty()) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
