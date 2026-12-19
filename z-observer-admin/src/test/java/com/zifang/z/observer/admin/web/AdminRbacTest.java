package com.zifang.z.observer.admin.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminRbacTest {

    private AdminAuthFilter filter;
    private MockMvc mvc;
    private AuditLog audit;

    @BeforeEach
    void setUp() {
        audit = new AuditLog(50);
        List<AdminAuthFilter.Credential> creds = Arrays.asList(
                new AdminAuthFilter.Credential("admin", "admin-tok"),
                new AdminAuthFilter.Credential("viewer", "viewer-tok"),
                new AdminAuthFilter.Credential("ingest", "ingest-tok"),
                new AdminAuthFilter.Credential("ops", "ops-tok"));
        Map<String, List<String>> rules = new LinkedHashMap<>();
        rules.put("ops", Arrays.asList("GET /api/**", "POST /api/silences"));
        filter = new AdminAuthFilter(creds, Collections.emptyList(), audit, rules);
        mvc = MockMvcBuilders.standaloneSetup(new StubController())
                .addFilters(filter)
                .build();
    }

    @Test
    void admin可读写所有接口() throws Exception {
        mvc.perform(get("/api/rules").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/rules").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/logs/ingest").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void viewer只能读不能写() throws Exception {
        mvc.perform(get("/api/rules").header("Authorization", "Bearer viewer-tok"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/rules").header("Authorization", "Bearer viewer-tok"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        mvc.perform(post("/api/logs/ingest").header("Authorization", "Bearer viewer-tok"))
                .andExpect(status().isForbidden());
    }

    @Test
    void ingest只能写日志入口() throws Exception {
        mvc.perform(post("/api/logs/ingest").header("Authorization", "Bearer ingest-tok"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/rules").header("Authorization", "Bearer ingest-tok"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/rules").header("Authorization", "Bearer ingest-tok"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 自定义角色策略可按方法路径细粒度授权() throws Exception {
        mvc.perform(get("/api/rules").header("Authorization", "Bearer ops-tok"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/silences").header("Authorization", "Bearer ops-tok"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/rules").header("Authorization", "Bearer ops-tok"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 未知令牌仍为401且响应不回显令牌() throws Exception {
        mvc.perform(get("/api/rules").header("Authorization", "Bearer nope-secret"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/rules").header("Authorization", "Bearer viewer-tok"))
                .andExpect(status().isForbidden());
        org.assertj.core.api.Assertions.assertThat(audit.recent(10))
                .anySatisfy(e -> {
                    org.assertj.core.api.Assertions.assertThat(e.get("actor")).isEqualTo("viewer");
                    org.assertj.core.api.Assertions.assertThat(e.get("status")).isEqualTo(403);
                })
                .noneSatisfy(e -> org.assertj.core.api.Assertions.assertThat(String.valueOf(e))
                        .contains("viewer-tok"));
    }

    @RestController
    static class StubController {
        @GetMapping("/api/rules")
        public Map<String, Object> rules() {
            return Collections.singletonMap("ok", Boolean.TRUE);
        }

        @PostMapping("/api/rules")
        public Map<String, Object> addRule(@RequestBody(required = false) String body) {
            return Collections.singletonMap("ok", Boolean.TRUE);
        }

        @PostMapping("/api/silences")
        public Map<String, Object> silence(@RequestBody(required = false) String body) {
            return Collections.singletonMap("ok", Boolean.TRUE);
        }

        @PostMapping("/api/logs/ingest")
        public Map<String, Object> ingest(@RequestBody(required = false) String body) {
            return Collections.singletonMap("accepted", 0);
        }
    }
}
