package com.zifang.z.observer.admin.config;

import com.zifang.z.observer.admin.metric.MetricQuery;
import com.zifang.z.observer.admin.metric.PrometheusHttpClient;
import com.zifang.z.observer.admin.metric.TsdbMetricStore;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.admin.store.TraceStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = PersistenceDisabledConfigTest.TestApp.class,
        properties = {
                "z.observer.collector-port=0",
                "z.observer.prometheus-url=http://127.0.0.1:1",
                "z.observer.scrape-interval-millis=3600000",
                "z.observer.evaluate-interval-millis=3600000",
                "z.observer.scrape-urls=http://127.0.0.1:1/metrics",
                "z.observer.tsdb.enabled=false",
                "z.observer.storage.log.enabled=false",
                "z.observer.storage.trace.enabled=false"
        })
class PersistenceDisabledConfigTest {

    @SpringBootApplication
    @Import(ObserverAdminConfiguration.class)
    static class TestApp {
    }

    @Autowired
    private ApplicationContext ctx;

    @Test
    void 关闭开关后退回Prometheus查询与纯内存存储() {
        assertThat(ctx.getBeansOfType(TsdbMetricStore.class)).isEmpty();
        assertThat(ctx.getBean(MetricQuery.class)).isInstanceOf(PrometheusHttpClient.class);
        assertThat(ctx.getBean(LogStore.class).hasPersistence()).isFalse();
        assertThat(ctx.getBean(TraceStore.class).hasPersistence()).isFalse();
    }
}
