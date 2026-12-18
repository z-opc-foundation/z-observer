package com.zifang.z.observer.admin.config;

import com.zifang.z.observer.admin.ObserverAdminProperties;
import com.zifang.z.observer.admin.metric.MetricQuery;
import com.zifang.z.observer.admin.metric.Series;
import com.zifang.z.observer.admin.metric.TsdbMetricQuery;
import com.zifang.z.observer.admin.metric.TsdbMetricStore;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.admin.store.TraceStore;
import com.zifang.z.observer.core.model.LogEvent;
import com.zifang.z.observer.core.model.SpanData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = PersistenceConfigTest.TestApp.class)
class PersistenceConfigTest {

    @SpringBootApplication
    @Import(ObserverAdminConfiguration.class)
    static class TestApp {
    }

    private static final Path ROOT;

    static {
        try {
            ROOT = Files.createTempDirectory("z-observer-persist-config-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("z.observer.collector-port", () -> "0");
        registry.add("z.observer.prometheus-url", () -> "http://127.0.0.1:1");
        registry.add("z.observer.scrape-interval-millis", () -> "3600000");
        registry.add("z.observer.evaluate-interval-millis", () -> "3600000");
        registry.add("z.observer.scrape-urls", () -> "http://127.0.0.1:1/metrics");
        registry.add("z.observer.tsdb.dir", () -> ROOT.resolve("tsdb").toString());
        registry.add("z.observer.storage.log.dir", () -> ROOT.resolve("logs").toString());
        registry.add("z.observer.storage.trace.dir", () -> ROOT.resolve("traces").toString());
    }

    @Autowired
    private ApplicationContext ctx;

    @Test
    void 默认配置装配TSDB和文件持久化() {
        TsdbMetricStore tsdb = ctx.getBean(TsdbMetricStore.class);
        assertThat(tsdb.isInMemory()).isFalse();
        assertThat(tsdb.isDegraded()).isFalse();
        assertThat(tsdb.directory()).isEqualTo(ROOT.resolve("tsdb"));

        MetricQuery query = ctx.getBean(MetricQuery.class);
        assertThat(query).isInstanceOf(TsdbMetricQuery.class);
        tsdb.writeSample("z_config_metric", 1000L,
                Collections.singletonMap("job", "z-observer"), 9.0);
        List<Series> result = query.instant("z_config_metric", 1000L);
        assertThat(result).hasSize(1);
        assertThat(result.get(0).value()).isEqualTo(9.0);

        LogStore logs = ctx.getBean(LogStore.class);
        TraceStore traces = ctx.getBean(TraceStore.class);
        assertThat(logs.hasPersistence()).isTrue();
        assertThat(traces.hasPersistence()).isTrue();
        logs.append(LogEvent.builder().timestampMillis(1000L).level("INFO")
                .logger("ConfigTest").thread("main").message("persist me").build());
        traces.append(SpanData.builder().traceId("t1").spanId("s1").name("op")
                .startTimeMillis(1000L).endTimeMillis(1010L).build());
        assertThat(logs.persistenceFailureCount()).isZero();
        assertThat(traces.persistenceFailureCount()).isZero();
        assertThat(Files.exists(ROOT.resolve("logs").resolve("olap").resolve("catalog.dat"))).isTrue();
        assertThat(Files.exists(ROOT.resolve("traces").resolve("olap").resolve("catalog.dat"))).isTrue();
    }

    @Test
    void 配置属性默认值合理() {
        ObserverAdminProperties def = new ObserverAdminProperties();
        assertThat(def.getTsdb().isEnabled()).isTrue();
        assertThat(def.getTsdb().isInMemory()).isFalse();
        assertThat(def.getTsdb().getDir()).isEqualTo("./data/z-observer-tsdb");
        assertThat(def.getTsdb().getPartitionMillis()).isEqualTo(3_600_000L);
        assertThat(def.getStorage().getLog().isEnabled()).isTrue();
        assertThat(def.getStorage().getLog().getDir()).isEqualTo("./data/z-observer-logs");
        assertThat(def.getStorage().getLog().isOlap()).isTrue();
        assertThat(def.getStorage().getTrace().isEnabled()).isTrue();
        assertThat(def.getStorage().getTrace().getDir()).isEqualTo("./data/z-observer-traces");
        assertThat(def.getStorage().getTrace().isOlap()).isTrue();
    }
}
