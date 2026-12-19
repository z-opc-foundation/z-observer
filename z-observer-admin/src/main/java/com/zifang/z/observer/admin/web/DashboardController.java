package com.zifang.z.observer.admin.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Kibana 式保存的看板：服务端持久化，供团队共享。 */
@RestController
@RequestMapping("/api/dashboards")
public class DashboardController {

    private final DashboardStore store;

    public DashboardController(DashboardStore store) {
        this.store = store;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return store.list();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable("id") String id) {
        Map<String, Object> found = store.get(id);
        if (found == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(notFound(id));
        }
        return ResponseEntity.ok(found);
    }

    @PostMapping
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return store.save(null, body);
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable("id") String id,
                                      @RequestBody Map<String, Object> body) {
        return store.save(id, body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable("id") String id) {
        boolean deleted = store.delete(id);
        if (!deleted) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(notFound(id));
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("deleted", Boolean.TRUE);
        m.put("id", id);
        return ResponseEntity.ok(m);
    }

    private static Map<String, Object> notFound(String id) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("status", Integer.valueOf(404));
        m.put("error", "看板不存在: " + id);
        return m;
    }
}
