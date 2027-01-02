package com.zifang.z.observer.admin.metric;

import com.zifang.z.observer.admin.scrape.ScrapeLoop;
import com.zifang.z.observer.admin.scrape.ScrapeTarget;
import com.zifang.util.monitor.exporter.prometheus.PrometheusSample;
import com.zifang.util.monitor.exporter.prometheus.PrometheusTextParser;
import com.zifang.z.tsdb.WritePoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把一次采集轮次解析出的样本写入 z-tsdb，并补齐 {@code up} 合成指标。
 *
 * <p>写失败只计数不抛出（{@link TsdbMetricStore#writeBatch(List)} 已隔离）；
 * 发现源故障的轮次不写任何指标，避免把「发现源自己抖了」写成一片 target down。
 */
public final class MetricIngestion {

    private MetricIngestion() {
    }

    /**
     * @return 实际写入的点数；未写入返回 0
     */
    public static int ingestRound(TsdbMetricStore store, ScrapeLoop.Round round,
                                  List<ScrapeTarget> liveTargets, long nowMillis) {
        if (store == null || round == null || round.isDiscoverFailed()) {
            return 0;
        }
        List<WritePoint> points = new ArrayList<WritePoint>();
        Map<String, List<PrometheusSample>> parsed = round.parsedSamples();
        if (liveTargets != null) {
            for (ScrapeTarget target : liveTargets) {
                if (target == null) {
                    continue;
                }
                String id = target.id();
                boolean ok = parsed.containsKey(id);
                Map<String, String> upTags = new LinkedHashMap<String, String>();
                upTags.put("job", target.instanceLabel());
                upTags.put("instance", target.instanceLabel());
                points.add(new WritePoint("up", nowMillis, upTags,
                        java.util.Collections.<String, Object>singletonMap(
                                TsdbMetricStore.VALUE_FIELD, Double.valueOf(ok ? 1.0d : 0.0d))));

                if (!ok) {
                    continue;
                }
                for (PrometheusSample sample : parsed.get(id)) {
                    if (sample == null || sample.name() == null || sample.name().trim().isEmpty()) {
                        continue;
                    }
                    Map<String, String> tags = sanitizeLabels(sample.labels());
                    tags.putIfAbsent("job", target.instanceLabel());
                    tags.putIfAbsent("instance", target.instanceLabel());
                    long ts = sample.timestampMillis() != null
                            ? sample.timestampMillis().longValue() : nowMillis;
                    points.add(new WritePoint(sample.name().trim(), ts, tags,
                            java.util.Collections.<String, Object>singletonMap(
                                    TsdbMetricStore.VALUE_FIELD,
                                    Double.valueOf(sample.value()))));
                }
            }
        }
        if (points.isEmpty()) {
            return 0;
        }
        return store.writeBatch(points) ? points.size() : 0;
    }

    private static Map<String, String> sanitizeLabels(Map<String, String> labels) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (labels == null) {
            return out;
        }
        for (Map.Entry<String, String> e : labels.entrySet()) {
            if (e.getKey() != null && !e.getKey().isEmpty() && e.getValue() != null) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }
}
