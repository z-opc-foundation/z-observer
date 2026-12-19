package com.zifang.z.observer.admin.web;

import com.zifang.z.meta.api.annotation.BizApi;
import com.zifang.z.meta.api.annotation.BizField;
import com.zifang.z.meta.api.annotation.BizParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 管理面审计查询：最近的写操作与鉴权失败记录（受管理面 bearer 鉴权保护）。 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final AuditLog auditLog;

    public AuditController(AuditLog auditLog) {
        this.auditLog = auditLog;
    }

    @GetMapping
    @BizApi(summary = "recent audit entries", description = "", tags = { "z-observer" })
    public Map<String, Object> recent(
            @RequestParam(value = "limit", required = false, defaultValue = "100")
            @BizParam(name = "limit", type = BizField.FieldType.INTEGER, description = "", position = BizParam.Position.QUERY) int limit) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("size", Integer.valueOf(auditLog.size()));
        out.put("entries", auditLog.recent(limit));
        return out;
    }
}
