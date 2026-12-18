package com.zifang.z.observer.admin.scrape;

import com.zifang.z.observer.admin.metric.MetricIngestion;
import com.zifang.z.observer.admin.metric.Series;
import com.zifang.z.observer.admin.metric.TsdbMetricQuery;
import com.zifang.z.observer.admin.metric.TsdbMetricStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScrapeToTsdbTest {

    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext("/", (HttpExchange x) -> {
            String id = x.getRequestURI().getPath().split("/")[1];
            String body = "good".equals(id)
                    ? "# TYPE z_good_metric gauge\nz_good_metric{env=\"prod\"} 7.5\n" : null;
            int code = body == null ? 503 : 200;
            byte[] bytes = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = x.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void 采集样本与up指标写入时序库并可查询() {
        TargetSource source = new TargetSource() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public List<ScrapeTarget> discover() {
                return Arrays.asList(
                        new ScrapeTarget("good", base + "good/metrics"),
                        new ScrapeTarget("dead", base + "dead/metrics"));
            }
        };
        ScrapeLoop loop = new ScrapeLoop(source, new TargetRegistry(), new Scraper(3000));
        long now = 50_000L;
        ScrapeLoop.Round round = loop.run(now);
        assertThat(round.okCount()).isEqualTo(1);
        assertThat(round.failCount()).isEqualTo(1);

        TsdbMetricStore store = TsdbMetricStore.inMemory(60_000L);
        try {
            int written = MetricIngestion.ingestRound(store, round, loop.registry().live(), now);
            assertThat(written).isGreaterThanOrEqualTo(3);
            TsdbMetricQuery query = new TsdbMetricQuery(store);

            List<Series> metric = query.instant("z_good_metric{env=\"prod\",job=\"good\"}", now);
            assertThat(metric).hasSize(1);
            assertThat(metric.get(0).value()).isEqualTo(7.5);

            List<Series> upGood = query.instant("up{job=\"good\"}", now);
            assertThat(upGood).hasSize(1);
            assertThat(upGood.get(0).value()).isEqualTo(1.0);

            List<Series> upDead = query.instant("up{job=\"dead\"}", now);
            assertThat(upDead).hasSize(1);
            assertThat(upDead.get(0).value()).isEqualTo(0.0);

            List<Series> regex = query.instant("up{job=~\"g.*\"}", now);
            assertThat(regex).hasSize(1);
        } finally {
            store.close();
        }
    }
}
