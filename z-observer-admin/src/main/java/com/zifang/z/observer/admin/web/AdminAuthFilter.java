package com.zifang.z.observer.admin.web;

import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理面的入站鉴权闸门（多角色 bearer 令牌 + 方法/路径 RBAC）。
 *
 * <p><b>为什么整条链都挡。</b> 管理面写端点（规则/静默/抑制）能直接把监控关掉，
 * 只保护读端点等于没保护。
 *
 * <p><b>角色。</b> 内置三种角色：{@code admin}（全部）、{@code viewer}（GET/HEAD/OPTIONS
 * {@code /api/**}）、{@code ingest}（仅 POST {@code /api/logs/ingest}）。角色策略可通过
 * {@code z.observer.admin.auth.role-rules} 覆盖/扩展；令牌只从环境变量 / Secret 注入。
 *
 * <p><b>失败语义。</b> 缺失/未知令牌 => 401 + {@code WWW-Authenticate}（RFC 6750）；
 * 令牌有效但角色无权 => 403。令牌比较使用 {@link MessageDigest#isEqual} 常数时间比较。
 * 响应与审计里都不回显令牌。
 */
public class AdminAuthFilter extends OncePerRequestFilter {

    /** 挑战的 realm。 */
    public static final String REALM = "z-observer-admin";

    private static final String BEARER_PREFIX = "Bearer ";

    /** 一个令牌及其角色。 */
    public static final class Credential {
        final String role;
        final byte[] token;

        public Credential(String role, String token) {
            if (role == null || role.trim().isEmpty()) {
                throw new IllegalArgumentException("角色必填");
            }
            if (token == null || token.trim().isEmpty()) {
                throw new IllegalArgumentException("令牌必填");
            }
            this.role = role.trim();
            this.token = token.trim().getBytes(StandardCharsets.UTF_8);
        }
    }

    private final List<Credential> credentials;
    private final List<String> excludedPaths;
    private final AuditLog auditLog;
    private final Map<String, List<Rule>> rulesByRole;

    /**
     * @param token         期望的 bearer 令牌（明文，**只留在内存里**），角色固定为 admin。
     * @param excludedPaths 免鉴权的路径前缀。
     */
    public AdminAuthFilter(String token, List<String> excludedPaths) {
        this(token, excludedPaths, null);
    }

    public AdminAuthFilter(String token, List<String> excludedPaths, AuditLog auditLog) {
        this(Collections.singletonList(new Credential("admin", token)), excludedPaths, auditLog,
                null);
    }

    public AdminAuthFilter(List<Credential> credentials, List<String> excludedPaths,
                           AuditLog auditLog, Map<String, List<String>> roleRules) {
        if (credentials == null || credentials.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个令牌");
        }
        this.credentials = new ArrayList<Credential>(credentials);
        this.auditLog = auditLog;
        this.excludedPaths = new ArrayList<String>();
        if (excludedPaths != null) {
            for (String p : excludedPaths) {
                if (p != null && !p.trim().isEmpty()) {
                    this.excludedPaths.add(p.trim());
                }
            }
        }
        this.rulesByRole = buildRules(roleRules);
    }

    private static Map<String, List<Rule>> buildRules(Map<String, List<String>> overrides) {
        Map<String, List<String>> defs = new LinkedHashMap<String, List<String>>();
        defs.put("admin", Collections.singletonList("*"));
        defs.put("viewer", java.util.Arrays.asList(
                "GET /api/**", "HEAD /api/**", "OPTIONS /api/**"));
        defs.put("ingest", Collections.singletonList("POST /api/logs/ingest"));
        if (overrides != null) {
            for (Map.Entry<String, List<String>> e : overrides.entrySet()) {
                if (e.getKey() != null) {
                    defs.put(e.getKey().trim(), e.getValue());
                }
            }
        }
        Map<String, List<Rule>> out = new LinkedHashMap<String, List<Rule>>();
        for (Map.Entry<String, List<String>> e : defs.entrySet()) {
            List<Rule> list = new ArrayList<Rule>();
            if (e.getValue() != null) {
                for (String raw : e.getValue()) {
                    Rule r = Rule.parse(raw);
                    if (r != null) {
                        list.add(r);
                    }
                }
            }
            out.put(e.getKey(), list);
        }
        return out;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (isExcluded(path)) {
            chain.doFilter(request, response);
            return;
        }
        String presented = bearerOf(request.getHeader("Authorization"));
        String role = authenticate(presented);
        if (role == null) {
            unauthorized(request, response);
            record(request, "anonymous", HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if (!isAllowed(role, request.getMethod(), path)) {
            forbidden(response, role, request.getMethod(), path);
            record(request, role, HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException e) {
            record(request, role, 500);
            throw e;
        }
        record(request, role, response.getStatus());
    }

    /** 遍历所有凭据并做常数时间比较；命中返回角色，否则 null。 */
    private String authenticate(String presented) {
        if (presented == null) {
            return null;
        }
        byte[] bytes = presented.getBytes(StandardCharsets.UTF_8);
        String matched = null;
        for (Credential c : credentials) {
            if (MessageDigest.isEqual(c.token, bytes) && matched == null) {
                matched = c.role;
            }
        }
        return matched;
    }

    private boolean isAllowed(String role, String method, String path) {
        List<Rule> rules = rulesByRole.get(role);
        if (rules == null) {
            return false;
        }
        for (Rule r : rules) {
            if (r.matches(method, path)) {
                return true;
            }
        }
        return false;
    }

    private void record(HttpServletRequest request, String actor, int status) {
        if (auditLog == null) {
            return;
        }
        String method = request.getMethod();
        boolean mutating = !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)
                && !"OPTIONS".equalsIgnoreCase(method);
        if (!mutating && status < 400) {
            return;
        }
        auditLog.record(method, request.getRequestURI(), actor, status);
    }

    private boolean isExcluded(String path) {
        if (path == null) {
            return false;
        }
        for (String p : excludedPaths) {
            if (path.equals(p) || path.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private void unauthorized(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer realm=\"" + REALM + "\"");
        writeJson(response, "{\"error\":\"unauthorized\","
                + "\"message\":\"需要 Authorization: Bearer <token>\"}");
    }

    private void forbidden(HttpServletResponse response, String role, String method, String path)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        writeJson(response, "{\"error\":\"forbidden\",\"message\":\"角色 " + jsonEscape(role)
                + " 无权访问 " + jsonEscape(method + " " + path) + "\"}");
    }

    private static void writeJson(HttpServletResponse response, String body) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        // ⚠ **不把收到的头原样回显**：回显等于把凭据写进日志与响应体。
        response.getWriter().write(body);
    }

    private static String jsonEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 取 bearer 令牌；头缺失或格式不对 ⇒ null。 */
    static String bearerOf(String authorization) {
        if (authorization == null) {
            return null;
        }
        String a = authorization.trim();
        if (a.length() <= BEARER_PREFIX.length()) {
            return null;
        }
        if (!a.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String v = a.substring(BEARER_PREFIX.length()).trim();
        return v.isEmpty() ? null : v;
    }

    /** 单条方法+路径规则。 */
    static final class Rule {
        private final String method;
        private final String pathPattern;
        private final boolean all;

        private Rule(boolean all, String method, String pathPattern) {
            this.all = all;
            this.method = method;
            this.pathPattern = pathPattern;
        }

        static Rule parse(String raw) {
            if (raw == null) {
                return null;
            }
            String s = raw.trim();
            if (s.isEmpty()) {
                return null;
            }
            if ("*".equals(s)) {
                return new Rule(true, "*", "*");
            }
            int sp = s.indexOf(' ');
            if (sp <= 0) {
                throw new IllegalArgumentException("非法角色规则（应为 \"METHOD /path/**\"）: " + raw);
            }
            String method = s.substring(0, sp).trim().toUpperCase();
            String path = s.substring(sp + 1).trim();
            if (method.isEmpty() || path.isEmpty()) {
                throw new IllegalArgumentException("非法角色规则: " + raw);
            }
            return new Rule(false, method, path);
        }

        boolean matches(String requestMethod, String requestPath) {
            if (all) {
                return true;
            }
            if (!"*".equals(method) && !method.equalsIgnoreCase(requestMethod)) {
                return false;
            }
            if (pathPattern.endsWith("/**")) {
                String prefix = pathPattern.substring(0, pathPattern.length() - 3);
                return requestPath.equals(prefix) || requestPath.startsWith(prefix + "/");
            }
            if (pathPattern.endsWith("*")) {
                return requestPath.startsWith(pathPattern.substring(0, pathPattern.length() - 1));
            }
            return requestPath.equals(pathPattern);
        }
    }
}
