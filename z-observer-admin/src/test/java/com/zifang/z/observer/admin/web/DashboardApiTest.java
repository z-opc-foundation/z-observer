package com.zifang.z.observer.admin.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.Collections;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DashboardApiTest {

    @TempDir
    Path dir;

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new DashboardController(new DashboardStore(dir)))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @Test
    void 看板增删改查并落盘() throws Exception {
        MockMvc mvc = mvc();
        String body = "{\"title\":\"核心链路\",\"refreshIntervalMs\":15000,\"panels\":["
                + "{\"id\":\"p1\",\"type\":\"metric\",\"title\":\"up\",\"promql\":\"up\"}]}";
        String resp = mvc.perform(post("/api/dashboards").contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.title").value("核心链路"))
                .andExpect(jsonPath("$.panels[0].type").value("metric"))
                .andReturn().getResponse().getContentAsString();
        int at = resp.indexOf("\"id\":\"");
        String id = resp.substring(at + 6, resp.indexOf('"', at + 6));

        mvc.perform(get("/api/dashboards"))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/dashboards/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("核心链路"));

        mvc.perform(put("/api/dashboards/" + id).contentType("application/json")
                        .content("{\"title\":\"核心链路v2\",\"panels\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("核心链路v2"))
                .andExpect(jsonPath("$.panels.length()").value(0));

        // 重新加载 store 证明已落盘
        MockMvc reloaded = mvc();
        reloaded.perform(get("/api/dashboards/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("核心链路v2"));

        mvc.perform(delete("/api/dashboards/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
        mvc.perform(get("/api/dashboards/" + id)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/dashboards/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void 非法看板返400() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new DashboardController(new DashboardStore(dir)))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
        mvc.perform(post("/api/dashboards").contentType("application/json").content("{\"panels\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/dashboards").contentType("application/json").content("{\"title\":\"x\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/dashboards").contentType("application/json")
                        .content("{\"title\":\"x\",\"panels\":[\"bad\"]}"))
                .andExpect(status().isBadRequest());
    }
}
