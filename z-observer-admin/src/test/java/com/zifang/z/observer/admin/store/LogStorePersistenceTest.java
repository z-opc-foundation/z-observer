package com.zifang.z.observer.admin.store;

import com.zifang.util.json.JsonUtil;
import com.zifang.z.observer.core.model.LogEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogStorePersistenceTest {

    private static LogEvent log(long ts, String level, String message, String traceId) {
        return LogEvent.builder()
                .timestampMillis(ts)
                .level(level)
                .logger("TestLogger")
                .thread("main")
                .message(message)
                .traceId(traceId)
                .fields(Collections.singletonMap("orderId", "o-1"))
                .build();
    }

    @Test
    void 日志持久化后重启恢复索引与环形缓冲(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("logs").resolve("logs.jsonl");
        JsonlFilePersistence<LogEvent> p1 = new JsonlFilePersistence<LogEvent>(file, LogEvent.class);
        LogStore store = new LogStore(1000, Long.MAX_VALUE, p1);
        store.append(log(1000L, "INFO", "订单创建成功", "t1"));
        store.append(log(2000L, "ERROR", "订单创建失败", "t2"));
        store.close();
        assertThat(Files.size(file)).isGreaterThan(0);

        JsonlFilePersistence<LogEvent> p2 = new JsonlFilePersistence<LogEvent>(file, LogEvent.class);
        LogStore reopened = new LogStore(1000, Long.MAX_VALUE, p2);
        try {
            assertThat(reopened.hasPersistence()).isTrue();
            assertThat(reopened.persistenceFailureCount()).isZero();
            assertThat(reopened.size()).isEqualTo(2);
            assertThat(reopened.search(LogQuery.builder().text("创建失败").build())).hasSize(1);
            assertThat(reopened.search(LogQuery.builder().level("ERROR").build())).hasSize(1);
            assertThat(reopened.search(LogQuery.builder().field("orderId", "o-1").build()))
                    .hasSize(2);
            // 回放不应重复写盘
            assertThat(Files.readAllLines(file, StandardCharsets.UTF_8)).hasSize(2);

            reopened.append(log(3000L, "INFO", "重启后的第三条", "t3"));
            reopened.close();
        } finally {
            reopened.close();
        }

        LogStore third = new LogStore(1000, Long.MAX_VALUE,
                new JsonlFilePersistence<LogEvent>(file, LogEvent.class));
        try {
            assertThat(third.size()).isEqualTo(3);
            assertThat(Files.readAllLines(file, StandardCharsets.UTF_8)).hasSize(3);
        } finally {
            third.close();
        }
    }

    @Test
    void 损坏行被跳过_不影响其它记录恢复(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("logs.jsonl");
        LogEvent valid = log(1000L, "INFO", "有效记录", "t1");
        Files.write(file, (JsonUtil.toJson(valid) + "\n{broken-line\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);

        LogStore store = new LogStore(100, Long.MAX_VALUE,
                new JsonlFilePersistence<LogEvent>(file, LogEvent.class));
        try {
            assertThat(store.size()).isEqualTo(1);
            assertThat(store.persistenceFailureCount()).isZero();
            assertThat(store.search(LogQuery.builder().text("有效").build())).hasSize(1);
        } finally {
            store.close();
        }
    }

    @Test
    void 持久化失败不拖垮写入主流程(@TempDir Path tmp) {
        StorePersistence<LogEvent> failing = new StorePersistence<LogEvent>() {
            @Override
            public List<LogEvent> loadAll() {
                throw new IllegalStateException("disk offline");
            }

            @Override
            public void append(LogEvent item) {
                throw new IllegalStateException("disk full");
            }

            @Override
            public void close() {
                throw new IllegalStateException("close failed");
            }
        };
        LogStore store = new LogStore(100, Long.MAX_VALUE, failing);
        assertThat(store.hasPersistence()).isTrue();
        long docId = store.append(log(1000L, "INFO", "内存仍可写", "t1"));
        assertThat(docId).isGreaterThanOrEqualTo(0L);
        assertThat(store.size()).isEqualTo(1);
        assertThat(store.search(LogQuery.builder().text("内存").build())).hasSize(1);
        // 回放失败 1 次 + 写入失败 1 次
        assertThat(store.persistenceFailureCount()).isEqualTo(2);
        store.close();
        assertThat(store.persistenceFailureCount()).isEqualTo(3);
    }
}
