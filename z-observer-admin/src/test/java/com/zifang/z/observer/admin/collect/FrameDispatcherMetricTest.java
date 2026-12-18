package com.zifang.z.observer.admin.collect;

import com.zifang.z.observer.admin.metric.Series;
import com.zifang.z.observer.admin.metric.TsdbMetricQuery;
import com.zifang.z.observer.admin.metric.TsdbMetricStore;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.admin.store.TraceStore;
import com.zifang.z.observer.core.protocol.FrameCodec;
import com.zifang.z.observer.core.protocol.FrameType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FrameDispatcherMetricTest {

    private static byte[] frame(FrameType type, String body) {
        return FrameCodec.encode(type, body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void METRIC_BATCH写入时序库并可查询() {
        TsdbMetricStore store = TsdbMetricStore.inMemory(60_000L);
        try {
            FrameDispatcher dispatcher = new FrameDispatcher(new LogStore(), new TraceStore(),
                    new HeartbeatTracker(), store);
            String body = "{\"instanceId\":\"inst-1\",\"samples\":[{\"name\":\"z_push_value\","
                    + "\"labels\":{\"values\":{\"job\":\"z-observer\"}},"
                    + "\"type\":\"GAUGE\",\"timestampMillis\":10000,\"value\":3.5}]}";
            assertThat(dispatcher.dispatch(frame(FrameType.METRIC_BATCH, body))).isTrue();
            assertThat(dispatcher.metricBatchCount()).isEqualTo(1);
            assertThat(dispatcher.metricSampleCount()).isEqualTo(1);

            TsdbMetricQuery query = new TsdbMetricQuery(store);
            List<Series> result = query.instant("z_push_value{job=\"z-observer\"}", 10_000L);
            assertThat(result).hasSize(1);
            assertThat(result.get(0).value()).isEqualTo(3.5);
            assertThat(result.get(0).label("instance")).isEqualTo("inst-1");
            assertThat(dispatcher.rejectedCount()).isZero();
        } finally {
            store.close();
        }
    }

    @Test
    void 未装配时序库时METRIC_BATCH仍按原行为拒绝() {
        FrameDispatcher dispatcher = new FrameDispatcher(new LogStore(), new TraceStore(),
                new HeartbeatTracker());
        String body = "{\"instanceId\":\"inst-1\",\"samples\":[]}";
        assertThat(dispatcher.dispatch(frame(FrameType.METRIC_BATCH, body))).isFalse();
        assertThat(dispatcher.rejectedCount()).isEqualTo(1);
        assertThat(dispatcher.metricBatchCount()).isZero();
    }

    @Test
    void 非法METRIC_BATCH计为坏帧且不抛异常() {
        TsdbMetricStore store = TsdbMetricStore.inMemory(60_000L);
        try {
            FrameDispatcher dispatcher = new FrameDispatcher(new LogStore(), new TraceStore(),
                    new HeartbeatTracker(), store);
            assertThat(dispatcher.dispatch(frame(FrameType.METRIC_BATCH, "{not-json"))).isFalse();
            assertThat(dispatcher.dispatch(frame(FrameType.METRIC_BATCH,
                    "{\"instanceId\":\"i\",\"samples\":[{\"value\":1}]}"))).isFalse();
            assertThat(dispatcher.rejectedCount()).isEqualTo(2);
            assertThat(dispatcher.metricBatchCount()).isZero();
        } finally {
            store.close();
        }
    }
}
