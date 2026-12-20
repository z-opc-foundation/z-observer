package com.zifang.z.observer.starter.trace;

import com.zifang.z.observer.core.trace.Tracer;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 链路传播自动装配：servlet 应用默认挂 {@link TracePropagationFilter}，
 * 解析入站 {@code traceparent}/{@code X-Gray-Tag} 并绑定 MDC；{@link Tracer} 存在时额外产出 SERVER span。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "z.observer.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ObserverTraceProperties.class)
public class ObserverTraceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "zObserverTraceFilterRegistration")
    public ServletContextInitializer zObserverTraceFilterRegistration(ObjectProvider<Tracer> tracerProvider) {
        final TracePropagationFilter filter = new TracePropagationFilter(tracerProvider);
        return new ServletContextInitializer() {
            @Override
            public void onStartup(ServletContext servletContext) {
                FilterRegistration.Dynamic reg = servletContext.addFilter(TracePropagationFilter.FILTER_NAME, filter);
                if (reg == null) {
                    reg = (FilterRegistration.Dynamic) servletContext.getFilterRegistration(TracePropagationFilter.FILTER_NAME);
                }
                if (reg != null) {
                    reg.setAsyncSupported(true);
                    reg.addMappingForUrlPatterns(null, false, "/*");
                }
            }
        };
    }
}
