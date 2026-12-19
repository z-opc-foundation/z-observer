package com.zifang.z.observer.admin.web;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuditApiTest {

    @Test
    void 记录写操作与鉴权失败且不记录成功读请求() throws Exception {
        AuditLog audit = new AuditLog(10);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuditController(audit))
                .addFilters(new AdminAuthFilter("tok", Collections.emptyList(), audit))
                .build();

        mvc.perform(get("/api/audit")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/audit").header("Authorization", "Bearer tok")).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/audit").header("Authorization", "Bearer tok")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/audit").header("Authorization", "Bearer tok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(3))
                .andExpect(jsonPath("$.entries[0].method").value("DELETE"))
                .andExpect(jsonPath("$.entries[0].actor").value("admin"))
                .andExpect(jsonPath("$.entries[2].outcome").value("unauthorized"))
                .andExpect(jsonPath("$.entries[2].actor").value("anonymous"));

        // 成功的读请求不进审计（上一条 GET /api/audit 本身不应增加条数）
        mvc.perform(get("/api/audit").header("Authorization", "Bearer tok"))
                .andExpect(jsonPath("$.size").value(3));
    }
}
