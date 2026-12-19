package com.zifang.z.observer.admin.web;

import com.zifang.util.json.JsonUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 保存的看板（Dashboards）JSON 文件存储；写临时文件后原子替换。 */
public final class DashboardStore {

    private static final int MAX_PANELS = 50;

    private final Path file;
    private final Map<String, Map<String, Object>> dashboards = new LinkedHashMap<String, Map<String, Object>>();

    public DashboardStore(Path dir) {
        this.file = dir.resolve("dashboards.json");
        load();
    }

    public synchronized List<Map<String, Object>> list() {
        return new ArrayList<Map<String, Object>>(dashboards.values());
    }

    public synchronized Map<String, Object> get(String id) {
        return dashboards.get(id);
    }

    public synchronized Map<String, Object> save(String id, Map<String, Object> payload) {
        if (payload == null) {
            throw new IllegalArgumentException("看板内容必填");
        }
        Object titleObj = payload.get("title");
        String title = titleObj == null ? "" : String.valueOf(titleObj).trim();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("看板 title 必填");
        }
        Object panelsObj = payload.get("panels");
        if (!(panelsObj instanceof List)) {
            throw new IllegalArgumentException("看板 panels 必须是数组");
        }
        List<?> panels = (List<?>) panelsObj;
        if (panels.size() > MAX_PANELS) {
            throw new IllegalArgumentException("看板面板数超过上限: " + panels.size() + " > " + MAX_PANELS);
        }
        for (Object p : panels) {
            if (!(p instanceof Map)) {
                throw new IllegalArgumentException("panels 元素必须为对象");
            }
        }
        String useId = (id == null || id.trim().isEmpty())
                ? (payload.get("id") == null || String.valueOf(payload.get("id")).trim().isEmpty()
                    ? "dash-" + UUID.randomUUID().toString().substring(0, 8)
                    : String.valueOf(payload.get("id")).trim())
                : id.trim();
        long refresh = asLong(payload.get("refreshIntervalMs"), 30000L);
        if (refresh < 0L) {
            refresh = 0L;
        }
        Map<String, Object> saved = new LinkedHashMap<String, Object>();
        saved.put("id", useId);
        saved.put("title", title);
        saved.put("panels", new ArrayList<Object>(panels));
        saved.put("refreshIntervalMs", Long.valueOf(refresh));
        saved.put("updatedAtMillis", Long.valueOf(System.currentTimeMillis()));
        dashboards.put(useId, saved);
        persist();
        return saved;
    }

    public synchronized boolean delete(String id) {
        if (id == null) {
            return false;
        }
        boolean removed = dashboards.remove(id) != null;
        if (removed) {
            persist();
        }
        return removed;
    }

    private static long asLong(Object v, long fallback) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        if (v == null) {
            return fallback;
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return;
            }
            Object plain = JsonUtil.toPlainValue(JsonUtil.parse(text));
            if (!(plain instanceof List)) {
                return;
            }
            for (Object item : (List<?>) plain) {
                if (!(item instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> m = new LinkedHashMap<String, Object>((Map<String, Object>) item);
                Object id = m.get("id");
                if (id != null && !String.valueOf(id).trim().isEmpty()) {
                    dashboards.put(String.valueOf(id).trim(), m);
                }
            }
        } catch (Exception ignored) {
            // 损坏的看板文件按空存储启动，不阻断收端
        }
    }

    private void persist() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, JsonUtil.toJsonPretty(new ArrayList<Object>(dashboards.values()))
                    .getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("看板持久化失败: " + e.getMessage(), e);
        }
    }
}
