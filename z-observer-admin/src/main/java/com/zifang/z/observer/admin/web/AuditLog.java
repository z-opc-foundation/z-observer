package com.zifang.z.observer.admin.web;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理面写操作与鉴权失败审计（内存环形缓冲，最近 N 条）。
 *
 * <p>只记录方法、路径、操作人角色、状态码与时间；不记录请求头、查询串、请求体，
 * 避免把令牌或业务敏感数据写进审计。</p>
 */
public class AuditLog {

    private static final int DEFAULT_CAPACITY = 500;

    private final int capacity;
    private final Deque<Map<String, Object>> entries = new ArrayDeque<Map<String, Object>>();

    public AuditLog() {
        this(DEFAULT_CAPACITY);
    }

    public AuditLog(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity 必须为正");
        }
        this.capacity = capacity;
    }

    public synchronized void record(String method, String path, String actor, int status) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("timestampMillis", Long.valueOf(System.currentTimeMillis()));
        e.put("method", method);
        e.put("path", path);
        e.put("actor", actor);
        e.put("status", Integer.valueOf(status));
        e.put("outcome", status < 400 ? "success" : (status == 401 ? "unauthorized" : "error"));
        entries.addFirst(e);
        while (entries.size() > capacity) {
            entries.removeLast();
        }
    }

    public synchronized List<Map<String, Object>> recent(int limit) {
        int n = Math.max(1, Math.min(limit, capacity));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(n);
        for (Map<String, Object> e : entries) {
            if (out.size() >= n) break;
            out.add(Collections.unmodifiableMap(new LinkedHashMap<String, Object>(e)));
        }
        return out;
    }

    public synchronized int size() {
        return entries.size();
    }
}
