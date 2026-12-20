package com.zifang.z.observer.starter.trace;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.mock.web.MockServletContext;

import jakarta.servlet.DispatcherType;
import java.util.Collection;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ObserverTraceAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ObserverTraceAutoConfiguration.class));

    @Test
    void servlet应用默认注册传播过滤器() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(ObserverTraceAutoConfiguration.class);
            assertThat(ctx).hasBean("zObserverTraceFilterRegistration");
            ServletContextInitializer init = ctx.getBean("zObserverTraceFilterRegistration", ServletContextInitializer.class);
            final AtomicReference<String> name = new AtomicReference<String>();
            final AtomicBoolean async = new AtomicBoolean(false);
            final List<String> patterns = new CopyOnWriteArrayList<String>();
            MockServletContext servlet = new MockServletContext() {
                @Override
                public FilterRegistration.Dynamic addFilter(String filterName, Filter filter) {
                    name.set(filterName);
                    return new StubDynamic(patterns, async);
                }
            };
            init.onStartup(servlet);
            assertThat(name.get()).isEqualTo(TracePropagationFilter.FILTER_NAME);
            assertThat(async.get()).isTrue();
            assertThat(patterns).contains("/*");
        });
    }

    @Test
    void 关闭开关后不注册过滤器() {
        runner.withPropertyValues("z.observer.trace.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean("zObserverTraceFilterRegistration"));
    }

    @Test
    void 非servlet应用不注册过滤器() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ObserverTraceAutoConfiguration.class))
                .run(ctx -> assertThat(ctx).doesNotHaveBean("zObserverTraceFilterRegistration"));
    }

    private static final class StubDynamic implements FilterRegistration.Dynamic {
        private final List<String> patterns;
        private final AtomicBoolean async;

        private StubDynamic(List<String> patterns, AtomicBoolean async) {
            this.patterns = patterns;
            this.async = async;
        }

        @Override
        public void setAsyncSupported(boolean isAsyncSupported) {
            async.set(isAsyncSupported);
        }

        @Override
        public void addMappingForUrlPatterns(EnumSet<DispatcherType> dispatcherTypes,
                                             boolean isMatchAfter, String... urlPatterns) {
            patterns.addAll(Arrays.asList(urlPatterns));
        }

        @Override
        public Collection<String> getUrlPatternMappings() {
            return patterns;
        }

        @Override
        public void addMappingForServletNames(EnumSet<DispatcherType> dispatcherTypes,
                                              boolean isMatchAfter, String... servletNames) {
        }

        @Override
        public Collection<String> getServletNameMappings() {
            return Collections.<String>emptyList();
        }

        @Override
        public String getName() {
            return TracePropagationFilter.FILTER_NAME;
        }

        @Override
        public String getClassName() {
            return TracePropagationFilter.class.getName();
        }

        @Override
        public boolean setInitParameter(String name, String value) {
            return false;
        }

        @Override
        public String getInitParameter(String name) {
            return null;
        }

        @Override
        public Set<String> setInitParameters(Map<String, String> initParameters) {
            return Collections.<String>emptySet();
        }

        @Override
        public Map<String, String> getInitParameters() {
            return Collections.<String, String>emptyMap();
        }
    }
}
