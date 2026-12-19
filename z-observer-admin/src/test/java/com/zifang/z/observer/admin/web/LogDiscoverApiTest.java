package com.zifang.z.observer.admin.web;

import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.core.model.LogEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LogDiscoverApiTest {

    private LogStore logStore;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        logStore = new LogStore();
        mvc = MockMvcBuilders.standaloneSetup(
                        new LogQueryController(logStore),
                        new LogIngestController(logStore))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @Test
    void http写入支持事件数组与批次对象() throws Exception {
        String array = "[{\"timestampMillis\":1000,\"level\":\"ERROR\",\"logger\":\"app\","
                + "\"message\":\"boom\",\"fields\":{\"host\":\"node-a\",\"nested\":{\"k\":1}}},"
                + "{\"timestampMillis\":2000,\"level\":\"INFO\",\"message\":\"ok\"}]";
        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(array))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(2));
        String batch = "{\"instanceId\":\"i1\",\"events\":[{\"timestamp\":3000,\"level\":\"WARN\","
                + "\"message\":\"slow\",\"traceId\":\"t1\"}]}";
        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(1));

        mvc.perform(get("/api/logs"))
                .andExpect(jsonPath("$.length()").value(3));
        mvc.perform(get("/api/logs").param("field", "host=node-a"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].message").value("boom"))
                .andExpect(jsonPath("$[0].fields.nested").value("{\"k\":1}"));
        mvc.perform(get("/api/logs").param("traceId", "t1"))
                .andExpect(jsonPath("$[0].message").value("slow"));
    }

    @Test
    void 空请求体返400() throws Exception {
        mvc.perform(post("/api/logs/ingest").contentType("application/json").content(" "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void 直方图按间隔分桶且支持过滤() throws Exception {
        logStore.append(log(1000, "INFO"));
        logStore.append(log(1200, "ERROR"));
        logStore.append(log(2500, "ERROR"));

        mvc.perform(get("/api/logs/histogram").param("interval", "1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].start").value(1000))
                .andExpect(jsonPath("$[0].count").value(2))
                .andExpect(jsonPath("$[0].byLevel.ERROR").value(1))
                .andExpect(jsonPath("$[1].start").value(2000))
                .andExpect(jsonPath("$[1].count").value(1));

        mvc.perform(get("/api/logs/histogram").param("interval", "1000").param("level", "ERROR"))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].count").value(1));
    }

    @Test
    void 字段侧栏返回字段计数与Top值() throws Exception {
        logStore.append(LogEvent.builder().timestampMillis(1000).level("ERROR")
                .logger("L").message("a").fields(fields("host", "node-a")).build());
        logStore.append(LogEvent.builder().timestampMillis(1001).level("ERROR")
                .logger("L").message("b").fields(fields("host", "node-a")).build());
        logStore.append(LogEvent.builder().timestampMillis(1002).level("INFO")
                .logger("L").message("c").fields(fields("host", "node-b")).build());

        mvc.perform(get("/api/logs/fields").param("maxFields", "5").param("maxValues", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.fields[?(@.name=='field.host')].count").value(3))
                .andExpect(jsonPath("$.fields[?(@.name=='field.host')].values[0].value").value("node-a"))
                .andExpect(jsonPath("$.fields[?(@.name=='field.host')].values.length()").value(1));
    }

    private static LogEvent log(long ts, String level) {
        return LogEvent.builder().timestampMillis(ts).level(level)
                .logger("L").message("m" + ts).build();
    }

    private static Map<String, String> fields(String k, String v) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put(k, v);
        return m;
    }
}
