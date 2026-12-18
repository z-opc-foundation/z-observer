package com.zifang.z.observer.admin.metric;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TsdbMetricQueryTest {

    private static Map<String, String> tags(String... kv) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void 目录持久化写入_重启后仍可查询与聚合(@TempDir Path tmp) {
        Path dir = tmp.resolve("tsdb");
        long t0 = 1_700_000_000_000L;
        Map<String, String> a = tags("job", "z-observer", "instance", "host-a");
        Map<String, String> b = tags("job", "z-other", "instance", "host-b");

        TsdbMetricStore store = TsdbMetricStore.open(dir, 60_000L);
        assertThat(store.isDegraded()).isFalse();
        assertThat(store.isInMemory()).isFalse();
        store.writeSample("z_test_requests", t0, a, 10.0);
        store.writeSample("z_test_requests", t0 + 1_000L, a, 20.0);
        store.writeSample("z_test_requests", t0, b, 5.0);
        store.writeSample("z_test_counter", t0, a, 100.0);
        store.writeSample("z_test_counter", t0 + 10_000L, a, 160.0);
        store.close();

        // 重新打开同一目录（模拟进程重启），验证 WAL/段恢复
        TsdbMetricStore reopened = TsdbMetricStore.open(dir, 60_000L);
        try {
            TsdbMetricQuery query = new TsdbMetricQuery(reopened);

            List<Series> instant = query.instant("z_test_requests{job=\"z-observer\"}", t0 + 1_000L);
            assertThat(instant).hasSize(1);
            assertThat(instant.get(0).value()).isEqualTo(20.0);
            assertThat(instant.get(0).label("instance")).isEqualTo("host-a");

            List<Series> regex = query.instant("z_test_requests{job=~\"z-.*\"}", t0 + 1_000L);
            assertThat(regex).hasSize(2);

            List<Series> missing = query.instant("z_not_exists", t0 + 1_000L);
            assertThat(missing).isEmpty();

            List<Series> range = query.range("z_test_requests{job=\"z-observer\"}",
                    t0, t0 + 2_000L, 1_000L);
            assertThat(range).extracting(Series::value).containsExactly(10.0, 20.0);

            List<Series> sumByJob = query.instant("sum by (job) (z_test_requests)", t0 + 1_000L);
            assertThat(sumByJob).hasSize(2);
            double observerSum = 0;
            for (Series s : sumByJob) {
                if ("z-observer".equals(s.label("job"))) {
                    observerSum = s.value();
                }
            }
            assertThat(observerSum).isEqualTo(20.0);
            assertThat(sumByJob.get(0).label("instance")).isNull();

            List<Series> aggRange = query.range("sum by (job) (z_test_requests)",
                    t0, t0 + 2_000L, 1_000L);
            assertThat(aggRange).isNotEmpty();

            List<Series> rate = query.instant("rate(z_test_counter[1m])", t0 + 10_000L);
            assertThat(rate).hasSize(1);
            assertThat(rate.get(0).value()).isCloseTo(6.0, org.assertj.core.data.Offset.offset(1e-6));

            List<Series> increase = query.instant("increase(z_test_counter[1m])", t0 + 10_000L);
            assertThat(increase).hasSize(1);
            assertThat(increase.get(0).value()).isCloseTo(60.0,
                    org.assertj.core.data.Offset.offset(1e-6));

            assertThat(query.scalar("1+1", t0)).isEqualTo(2.0);
            assertThat(query.scalar("scalar(z_test_requests{job=\"z-observer\"})", t0 + 1_000L))
                    .isEqualTo(20.0);
            assertThat(query.lastSeenMillis("z_test_requests{job=\"z-observer\"}"))
                    .isEqualTo(t0 + 1_000L);
            assertThat(query.lastSeenMillis("z_not_exists")).isEqualTo(-1L);
        } finally {
            reopened.close();
        }
    }

    @Test
    void 内存模式可写入与查询_不落盘() {
        TsdbMetricStore store = TsdbMetricStore.inMemory(60_000L);
        try {
            assertThat(store.isInMemory()).isTrue();
            assertThat(store.isDegraded()).isFalse();
            store.writeSample("z_mem_metric", 10_000L, tags("job", "z-observer"), 42.0);
            TsdbMetricQuery query = new TsdbMetricQuery(store);
            List<Series> result = query.instant("z_mem_metric", 10_000L);
            assertThat(result).hasSize(1);
            assertThat(result.get(0).value()).isEqualTo(42.0);
            assertThat(query.range("z_mem_metric", 10_000L, 10_000L, 1_000L)).hasSize(1);
        } finally {
            store.close();
        }
    }

    @Test
    void 目录不可写时自动降级为内存模式(@TempDir Path tmp) throws Exception {
        Path blocker = tmp.resolve("not-a-dir");
        Files.write(blocker, "x".getBytes("UTF-8"));
        Path badDir = blocker.resolve("tsdb");

        TsdbMetricStore store = TsdbMetricStore.open(badDir, 60_000L);
        try {
            assertThat(store.isDegraded()).isTrue();
            assertThat(store.isInMemory()).isTrue();
            assertThat(store.degradationReason()).isNotBlank();
            assertThat(store.writeSample("z_degraded_metric", 5_000L,
                    tags("job", "z-observer"), 7.0)).isTrue();
            TsdbMetricQuery query = new TsdbMetricQuery(store);
            assertThat(query.instant("z_degraded_metric", 5_000L)).hasSize(1);
        } finally {
            store.close();
        }
    }

    @Test
    void 写入或语法失败不抛异常但查询失败抛异常(@TempDir Path tmp) {
        TsdbMetricStore store = TsdbMetricStore.open(tmp.resolve("tsdb"), 60_000L);
        TsdbMetricQuery query = new TsdbMetricQuery(store);
        assertThatThrownBy(() -> query.instant("rate(z_test_counter)", 1000L))
                .isInstanceOf(PrometheusQueryException.class);
        assertThatThrownBy(() -> query.instant("z_bad{job=}", 1000L))
                .isInstanceOf(PrometheusQueryException.class);
        assertThat(query.failureCount()).isGreaterThanOrEqualTo(2);

        // 已关闭的 Tsdb 上写入只计数，不向外抛
        store.close();
        assertThat(store.writeBatch(Collections.emptyList())).isTrue();
        Map<String, Object> fields = new LinkedHashMap<String, Object>();
        fields.put("value", 1.0);
        assertThat(store.write("z_after_close", 1000L, tags(), fields)).isFalse();
        assertThat(store.writeFailureCount()).isGreaterThanOrEqualTo(1);
    }
}
