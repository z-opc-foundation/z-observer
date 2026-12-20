package com.zifang.z.observer.starter.log;

import com.zifang.z.observer.core.model.LogEvent;
import com.zifang.z.observer.core.trace.Span;
import com.zifang.z.observer.core.trace.TraceContext;
import com.zifang.z.observer.core.trace.Tracer;
import com.zifang.z.observer.core.model.SpanData;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ObserverLogAppenderTest {

    @AfterEach
    void clean() {
        TraceContext.set(null);
    }

    @Test
    void convert从MDC提取traceId与spanId() {
        Map<String, String> mdc = new LinkedHashMap<String, String>();
        mdc.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        mdc.put("spanId", "00f067aa0ba902b7");
        mdc.put("orderId", "o-1");
        org.apache.logging.log4j.core.LogEvent event = Log4jLogEvent.newBuilder()
                .setLoggerName("com.example.App")
                .setLevel(Level.INFO)
                .setMessage(new SimpleMessage("hello"))
                .setThreadName("main")
                .setTimeMillis(123L)
                .setContextData(new org.apache.logging.log4j.util.SortedArrayStringMap(mdc))
                .build();
        LogEvent out = ObserverLogAppender.convert(event);
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", out.traceId());
        assertEquals("00f067aa0ba902b7", out.spanId());
        assertEquals("o-1", out.fields().get("orderId"));
        assertEquals("hello", out.message());
        assertEquals("INFO", out.level());
        assertEquals("main", out.thread());
    }

    @Test
    void convert无MDC时回退到当前observer_span() {
        Tracer t = new Tracer(new com.zifang.z.observer.core.transport.EventCollector() {
            @Override
            public void accept(LogEvent event) {
            }

            @Override
            public void accept(SpanData span) {
            }
        });
        Span span = t.startRoot("req", SpanData.SpanKind.SERVER);
        org.apache.logging.log4j.core.LogEvent event = Log4jLogEvent.newBuilder()
                .setLoggerName("com.example.App")
                .setLevel(Level.WARN)
                .setMessage(new SimpleMessage("warn"))
                .setTimeMillis(1L)
                .build();
        LogEvent out = ObserverLogAppender.convert(event);
        assertEquals(span.traceId(), out.traceId());
        assertEquals(span.spanId(), out.spanId());
    }

    @Test
    void convert无上下文时traceId为空() {
        org.apache.logging.log4j.core.LogEvent event = Log4jLogEvent.newBuilder()
                .setLoggerName("com.example.App")
                .setLevel(Level.DEBUG)
                .setMessage(new SimpleMessage("dbg"))
                .setTimeMillis(1L)
                .build();
        LogEvent out = ObserverLogAppender.convert(event);
        assertNull(out.traceId());
        assertNull(out.spanId());
    }
}
