package com.zifang.z.observer.starter.trace;

import com.zifang.util.core.gray.GrayContext;
import com.zifang.util.core.trace.TraceContextHolder;
import com.zifang.z.observer.core.model.LogEvent;
import com.zifang.z.observer.core.model.SpanData;
import com.zifang.z.observer.core.trace.TraceContext;
import com.zifang.z.observer.core.trace.Tracer;
import com.zifang.z.observer.core.transport.EventCollector;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TracePropagationFilterTest {

    private static final String UPSTREAM_TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String UPSTREAM_SPAN = "00f067aa0ba902b7";
    private static final String UPSTREAM_TP = "00-" + UPSTREAM_TRACE + "-" + UPSTREAM_SPAN + "-01";

    private final List<SpanData> spans = new CopyOnWriteArrayList<SpanData>();
    private final EventCollector collector = new EventCollector() {
        @Override
        public void accept(LogEvent event) {
        }

        @Override
        public void accept(SpanData span) {
            spans.add(span);
        }
    };

    @AfterEach
    void clean() {
        TraceContextHolder.stop();
        GrayContext.clear();
        TraceContext.set(null);
    }

    @Test
    void 入站绑定MDC与灰度并产出SERVER_span() throws Exception {
        AtomicReference<String> traceId = new AtomicReference<String>();
        AtomicReference<String> spanId = new AtomicReference<String>();
        AtomicReference<String> gray = new AtomicReference<String>();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/orders");
        req.addHeader("traceparent", UPSTREAM_TP);
        req.addHeader("X-Gray-Tag", "blue");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> {
            traceId.set(TraceContextHolder.currentTraceId());
            spanId.set(TraceContextHolder.currentSpanId());
            gray.set(GrayContext.current());
            ((HttpServletResponse) rs).setStatus(200);
        };
        new TracePropagationFilter(new Tracer(collector)).doFilter(req, res, chain);

        assertEquals(UPSTREAM_TRACE, traceId.get());
        assertNotNull(spanId.get());
        assertEquals(16, spanId.get().length());
        assertEquals("blue", gray.get());
        assertEquals(1, spans.size());
        SpanData span = spans.get(0);
        assertEquals(UPSTREAM_TRACE, span.traceId());
        assertEquals(spanId.get(), span.spanId());
        assertEquals(UPSTREAM_SPAN, span.parentSpanId());
        assertEquals(SpanData.SpanKind.SERVER, span.kind());
        assertEquals("GET /api/orders", span.name());
        assertEquals("OK", span.statusCode());
        assertEquals("200", span.attributes().get("http.status_code"));

        assertNull(TraceContextHolder.current());
        assertNull(GrayContext.current());
        assertNull(TraceContext.current());
    }

    @Test
    void 异常时span记ERROR且仍清理上下文() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/boom");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> {
            throw new IllegalStateException("炸了");
        };
        assertThrows(IllegalStateException.class,
                () -> new TracePropagationFilter(new Tracer(collector)).doFilter(req, res, chain));
        assertEquals(1, spans.size());
        assertEquals("ERROR", spans.get(0).statusCode());
        assertNull(TraceContextHolder.current());
    }

    @Test
    void 无Tracer时也传播不产出span() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/plain");
        req.addHeader("traceparent", UPSTREAM_TP);
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> traceId = new AtomicReference<String>();
        FilterChain chain = (rq, rs) -> traceId.set(TraceContextHolder.currentTraceId());
        new TracePropagationFilter((Tracer) null).doFilter(req, res, chain);
        assertEquals(UPSTREAM_TRACE, traceId.get());
        assertEquals(0, spans.size());
        assertNull(TraceContextHolder.current());
    }
}
