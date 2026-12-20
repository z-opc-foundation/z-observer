package com.zifang.z.observer.core.trace;

import com.zifang.util.core.gray.GrayContext;
import com.zifang.util.core.trace.TraceContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TracePropagationTest {

    private static final String UPSTREAM_TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String UPSTREAM_SPAN = "00f067aa0ba902b7";
    private static final String UPSTREAM_TP = "00-" + UPSTREAM_TRACE + "-" + UPSTREAM_SPAN + "-01";

    @AfterEach
    void clean() {
        TraceContextHolder.stop();
        GrayContext.clear();
        TraceContext.set(null);
    }

    @Test
    void 合法traceparent续接traceId并生成本段spanId() {
        TracePropagation.Inbound in = TracePropagation.begin(UPSTREAM_TP, "blue");
        try {
            assertEquals(UPSTREAM_TRACE, in.traceId());
            assertEquals(UPSTREAM_SPAN, in.parentSpanId());
            assertEquals(16, in.spanId().length());
            assertNotEquals(UPSTREAM_SPAN, in.spanId());
            assertEquals(UPSTREAM_TRACE, TraceContextHolder.currentTraceId());
            assertEquals(in.spanId(), TraceContextHolder.currentSpanId());
            assertEquals("blue", GrayContext.current());
            assertEquals(traceparent(in), TracePropagation.currentTraceparent());
        } finally {
            in.close();
        }
        assertNull(TraceContextHolder.current());
        assertNull(GrayContext.current());
    }

    @Test
    void 缺失或非法traceparent新建32位traceId() {
        TracePropagation.Inbound missing = TracePropagation.begin(null, null);
        assertNotNull(missing.traceId());
        assertEquals(32, missing.traceId().length());
        assertNull(missing.parentSpanId());
        missing.close();

        TracePropagation.Inbound bad = TracePropagation.begin("garbage", "");
        assertEquals(32, bad.traceId().length());
        assertNull(bad.parentSpanId());
        bad.close();
    }

    @Test
    void 大小写不敏感取头() {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("TraceParent", UPSTREAM_TP);
        headers.put("x-gray-tag", "green");
        assertEquals(UPSTREAM_TP, TracePropagation.header(headers, "traceparent"));
        assertEquals("green", TracePropagation.header(headers, "X-Gray-Tag"));
        assertNull(TracePropagation.header(headers, "missing"));
        assertNull(TracePropagation.header(null, "traceparent"));
    }

    @Test
    void 出站注入覆盖旧值并带灰度标签() {
        TracePropagation.Inbound in = TracePropagation.begin(UPSTREAM_TP, "blue");
        try {
            Map<String, String> out = new LinkedHashMap<String, String>();
            TracePropagation.injectHeaders(out);
            assertEquals(traceparent(in), out.get("traceparent"));
            assertEquals("blue", out.get("X-Gray-Tag"));
        } finally {
            in.close();
        }
        Map<String, String> empty = new LinkedHashMap<String, String>();
        TracePropagation.injectHeaders(empty);
        assertTrue(empty.isEmpty());
    }

    @Test
    void 嵌套入站关闭后恢复外层上下文() {
        TracePropagation.Inbound outer = TracePropagation.begin(UPSTREAM_TP, "blue");
        try {
            TracePropagation.Inbound inner = TracePropagation.begin("00-11111111111111111111111111111111-2222222222222222-01", "green");
            assertEquals("11111111111111111111111111111111", TraceContextHolder.currentTraceId());
            assertEquals("green", GrayContext.current());
            inner.close();
            assertEquals(UPSTREAM_TRACE, TraceContextHolder.currentTraceId());
            assertEquals("blue", GrayContext.current());
        } finally {
            outer.close();
        }
    }

    @Test
    void 线程池包装同时传播trace上下文与灰度标签() throws Exception {
        ExecutorService pool = TraceContext.propagating(Executors.newFixedThreadPool(1));
        try {
            TracePropagation.Inbound in = TracePropagation.begin(UPSTREAM_TP, "blue");
            try {
                AtomicReference<String> traceId = new AtomicReference<String>();
                AtomicReference<String> spanId = new AtomicReference<String>();
                AtomicReference<String> gray = new AtomicReference<String>();
                Callable<Void> task = new Callable<Void>() {
                    @Override
                    public Void call() {
                        traceId.set(TraceContextHolder.currentTraceId());
                        spanId.set(TraceContextHolder.currentSpanId());
                        gray.set(GrayContext.current());
                        return null;
                    }
                };
                pool.submit(task).get(5, TimeUnit.SECONDS);
                assertEquals(UPSTREAM_TRACE, traceId.get());
                assertEquals(in.spanId(), spanId.get());
                assertEquals("blue", gray.get());
            } finally {
                in.close();
            }
            assertFalse(TraceContextHolder.current() != null);
        } finally {
            pool.shutdownNow();
        }
    }

    private static String traceparent(TracePropagation.Inbound in) {
        return "00-" + in.traceId() + "-" + in.spanId() + "-01";
    }
}
