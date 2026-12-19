package com.zifang.z.observer.admin.web;

import com.zifang.z.observer.admin.store.LogStore;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.atomic.AtomicLong;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IngestQuotaTest {

    private static String events(int n) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"timestampMillis\":1000,\"level\":\"INFO\",\"message\":\"m").append(i).append("\"}");
        }
        return sb.append(']').toString();
    }

    @Test
    void 单批超限返413且每分钟超限返429() throws Exception {
        AtomicLong clock = new AtomicLong(0L);
        LogStore store = new LogStore();
        IngestQuota quota = new IngestQuota(5, 10L, clock::get);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new LogIngestController(store, quota),
                        new LogQueryController(store))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(events(6)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413));

        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(events(5)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(events(5)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(events(1)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429));

        // 进入下一分钟窗口后额度恢复
        clock.set(60_000L);
        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(events(5)))
                .andExpect(status().isOk());
    }

    @Test
    void 配额为0表示不限制() throws Exception {
        IngestQuota quota = new IngestQuota(0, 0L);
        quota.acquire(100000);
    }
}
