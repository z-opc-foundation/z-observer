package com.zifang.z.observer.starter.trace;

import com.zifang.z.observer.core.model.SpanData;
import com.zifang.z.observer.core.trace.Span;
import com.zifang.z.observer.core.trace.TracePropagation;
import com.zifang.z.observer.core.trace.Tracer;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;

/**
 * 入站链路传播过滤器：解析 W3C {@code traceparent} 与 {@code X-Gray-Tag}，绑定到
 * z-util 的 {@link com.zifang.util.core.trace.TraceContextHolder} / {@link com.zifang.util.core.gray.GrayContext}
 * （同时写 MDC），有 {@link Tracer} 时产出 SERVER span 并上报；请求结束时恢复线程上下文。
 */
public class TracePropagationFilter implements Filter {

    public static final String FILTER_NAME = "zObserverTraceFilter";

    private final ObjectProvider<Tracer> tracerProvider;

    public TracePropagationFilter(ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
    }

    public TracePropagationFilter(Tracer tracer) {
        final Tracer fixed = tracer;
        this.tracerProvider = new ObjectProvider<Tracer>() {
            @Override
            public Tracer getObject(Object... args) {
                return fixed;
            }

            @Override
            public Tracer getIfAvailable() {
                return fixed;
            }

            @Override
            public Tracer getIfUnique() {
                return fixed;
            }

            @Override
            public Tracer getObject() {
                return fixed;
            }
        };
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String traceparent = null;
        String grayTag = null;
        String method = null;
        String path = null;
        if (request instanceof HttpServletRequest) {
            HttpServletRequest req = (HttpServletRequest) request;
            traceparent = req.getHeader(TracePropagation.TRACEPARENT_HEADER);
            grayTag = req.getHeader(TracePropagation.GRAY_TAG_HEADER);
            method = req.getMethod();
            path = req.getRequestURI();
        }
        TracePropagation.Inbound inbound = TracePropagation.begin(traceparent, grayTag);
        Tracer tracer = tracerProvider == null ? null : tracerProvider.getIfAvailable();
        Span span = null;
        if (tracer != null) {
            span = tracer.startInbound(inbound.traceId(), inbound.parentSpanId(), inbound.spanId(),
                    spanName(method, path), SpanData.SpanKind.SERVER);
            if (method != null) {
                span.attribute("http.method", method);
            }
            if (path != null) {
                span.attribute("http.path", path);
            }
        }
        try {
            chain.doFilter(request, response);
            if (span != null) {
                int status = response instanceof HttpServletResponse
                        ? ((HttpServletResponse) response).getStatus() : 200;
                span.attribute("http.status_code", String.valueOf(status));
                span.status(status >= 500 ? "ERROR" : "OK", null);
            }
        } catch (IOException | ServletException | RuntimeException | Error e) {
            if (span != null) {
                span.error(e);
            }
            throw e;
        } finally {
            if (span != null) {
                tracer.endSpan(span);
            }
            inbound.close();
        }
    }

    private static String spanName(String method, String path) {
        if (method == null && path == null) {
            return "HTTP";
        }
        return (method == null ? "HTTP" : method) + " " + (path == null ? "/" : path);
    }
}
