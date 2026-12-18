package com.zifang.z.observer.admin.store;

import com.zifang.z.observer.core.model.SpanData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TraceStorePersistenceTest {

    private static SpanData span(String traceId, String spanId, String parent, long start) {
        return SpanData.builder()
                .traceId(traceId)
                .spanId(spanId)
                .parentSpanId(parent)
                .name("op-" + spanId)
                .startTimeMillis(start)
                .endTimeMillis(start + 10)
                .kind(SpanData.SpanKind.SERVER)
                .recorded(true)
                .attributes(java.util.Collections.singletonMap("http.method", "GET"))
                .statusCode("OK")
                .statusMessage("")
                .build();
    }

    @Test
    void 链路持久化后重启恢复树形查询(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("traces").resolve("traces.jsonl");
        TraceStore store = new TraceStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<SpanData>(file, SpanData.class));
        store.append(span("t1", "s1", null, 1000L));
        store.append(span("t1", "s2", "s1", 1010L));
        store.append(span("t2", "s9", null, 2000L));
        store.close();

        TraceStore reopened = new TraceStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<SpanData>(file, SpanData.class));
        try {
            assertThat(reopened.hasPersistence()).isTrue();
            assertThat(reopened.persistenceFailureCount()).isZero();
            assertThat(reopened.traceCount()).isEqualTo(2);
            assertThat(reopened.spans("t1")).hasSize(2);
            TraceStore.TraceTree tree = reopened.trace("t1");
            assertThat(tree).isNotNull();
            assertThat(tree.roots()).hasSize(1);
            assertThat(tree.roots().get(0).children()).hasSize(1);
            assertThat(tree.roots().get(0).span().name()).isEqualTo("op-s1");
            assertThat(tree.orphanCount()).isZero();

            // 回放不重复写盘；新 span 继续追加
            assertThat(java.nio.file.Files.readAllLines(file)).hasSize(3);
            reopened.append(span("t3", "s3", null, 3000L));
            reopened.close();
        } finally {
            reopened.close();
        }

        TraceStore third = new TraceStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<SpanData>(file, SpanData.class));
        try {
            assertThat(third.traceCount()).isEqualTo(3);
        } finally {
            third.close();
        }
    }

    @Test
    void 重复span回放不会重复计数(@TempDir Path tmp) {
        Path file = tmp.resolve("traces.jsonl");
        TraceStore store = new TraceStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<SpanData>(file, SpanData.class));
        SpanData s = span("t1", "s1", null, 1000L);
        store.append(s);
        store.append(s);
        store.close();

        TraceStore reopened = new TraceStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<SpanData>(file, SpanData.class));
        try {
            assertThat(reopened.spans("t1")).hasSize(1);
        } finally {
            reopened.close();
        }
    }

    @Test
    void 持久化失败不拖垮链路写入主流程(@TempDir Path tmp) {
        StorePersistence<SpanData> failing = new StorePersistence<SpanData>() {
            @Override
            public List<SpanData> loadAll() {
                return java.util.Collections.emptyList();
            }

            @Override
            public void append(SpanData item) {
                throw new IllegalStateException("disk full");
            }

            @Override
            public void close() {
            }
        };
        TraceStore store = new TraceStore(100, Long.MAX_VALUE, failing);
        store.append(span("t1", "s1", null, 1000L));
        assertThat(store.traceCount()).isEqualTo(1);
        assertThat(store.spans("t1")).hasSize(1);
        assertThat(store.persistenceFailureCount()).isEqualTo(1);
        store.close();
    }
}
