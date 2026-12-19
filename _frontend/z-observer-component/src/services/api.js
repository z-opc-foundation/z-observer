/**
 * z-observer 收端查询面的 API 客户端。
 *
 * <p>所有路径都带 /api/ 前缀：收端的 REST 与 SPA 路由靠这个前缀彻底隔开。
 * 少了前缀的话，浏览器直接刷新 /z-observer/logs 拿到的是 JSON 而不是页面。
 *
 * <p>axios 直接用，不用 createRequest 工厂：收端返回的是裸 JSON（不是 z-opc 那种
 * Result 信封），走统一拦截器反而要额外解包。
 */
import axios from 'axios'
import { readAdminToken } from './adminCredentials.js'

const http = axios.create({ timeout: 15000, auth: null })

// Dev Tools 控制台专用实例：保留原始 HTTP 状态码/响应头，便于展示 4xx/5xx 原文。
const rawHttp = axios.create({ timeout: 15000, auth: null, validateStatus: () => true })

http.interceptors.request.use(config => {
    // Do not inherit a host's global axios Authorization default. Only this
    // instance's private probe may supply a candidate instead of the saved token.
    if (!config.observerTokenProbe) {
        const token = readAdminToken()
        if (token) config.headers.set('Authorization', `Bearer ${token}`)
        else config.headers.delete('Authorization')
    }
    return config
})

rawHttp.interceptors.request.use(config => {
    // 同样不继承宿主 axios 全局 Authorization；只使用本组件保存的管理令牌。
    const token = readAdminToken()
    if (token) config.headers.set('Authorization', `Bearer ${token}`)
    else config.headers.delete('Authorization')
    return config
})

http.interceptors.response.use(
    (r) => r.data,
    (e) => {
        // Never expose axios config/headers or a server-reflected credential to UI.
        // This instance neither redirects the host nor clears any shared storage.
        const status = e?.response?.status
        const message = status === 401
            ? '管理令牌无效或已过期，请重新连接'
            : status >= 500
                ? '服务暂时不可用，请稍后重试'
                : status ? `请求失败（HTTP ${status}），请重试` : '网络连接失败，请检查网络后重试'
        const error = new Error(message)
        error.status = status
        error.code = e?.code === 'ERR_CANCELED' ? 'ERR_CANCELED' : undefined
        return Promise.reject(error)
    },
)

// Not a login API: verifies the candidate with the existing read-only endpoint.
export async function verifyAdminToken(token, signal) {
    const data = await http.get('/api/logs/status', {
        headers: { Authorization: `Bearer ${token}` },
        observerTokenProbe: true,
        signal,
    })
    if (!data || !Number.isFinite(data.liveLogs) || !Number.isFinite(data.evictedLogs)) {
        throw new Error('服务响应不符合日志状态格式，请检查连接地址后重试')
    }
}

export const logApi = {
    /** 关键词用空格分隔是「且」关系；中文按 unigram+bigram 建索引，无需分词 */
    search: (params) => http.get('/api/logs', { params }),
    /** Discover 时间直方图，返回按时间升序的非空桶（start/end/count/byLevel） */
    histogram: (params) => http.get('/api/logs/histogram', { params }),
    /** Discover 字段侧栏：命中字段计数与 Top 值 */
    fields: (params) => http.get('/api/logs/fields', { params }),
    ingest: (events) => http.post('/api/logs/ingest', events),
    status: () => http.get('/api/logs/status'),
}

export const traceApi = {
    recent: (limit = 20) => http.get('/api/traces', { params: { limit } }),
    /** 后端对不存在的 traceId 返 404，不是空树 —— 「没采到」和「采到但是空」要分得开 */
    tree: (traceId) => http.get(`/api/traces/${encodeURIComponent(traceId)}`),
}

export const alertApi = {
    list: () => http.get('/api/alerts'),
    addSilence: (payload) => http.post('/api/silences', payload),
    addInhibit: (payload) => http.post('/api/inhibits', payload),
}

export const metricApi = {
    instant: (promql, time) => http.get('/api/metrics/query', { params: { promql, time } }),
    range: (promql, from, to, step) =>
        http.get('/api/metrics/query-range', { params: { promql, from, to, step } }),
}

export const dashboardsApi = {
    list: () => http.get('/api/dashboards'),
    get: (id) => http.get(`/api/dashboards/${encodeURIComponent(id)}`),
    save: (dashboard) => dashboard.id
        ? http.put(`/api/dashboards/${encodeURIComponent(dashboard.id)}`, dashboard)
        : http.post('/api/dashboards', dashboard),
    remove: (id) => http.delete(`/api/dashboards/${encodeURIComponent(id)}`),
}

/**
 * 校验 Dev Tools 请求路径：只允许本站 /api 下的相对路径，
 * 防止把带 Bearer 令牌的请求发到外部地址或协议相对 URL（//host）。
 */
export function validateConsolePath(rawPath) {
    const path = String(rawPath || '').trim()
    if (!path) throw new Error('请求路径不能为空')
    if (/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(path) || path.startsWith('//')) {
        throw new Error('只允许请求本站 /api/ 路径，不能填写完整 URL')
    }
    if (!path.startsWith('/api/') && path !== '/api') {
        throw new Error('只允许请求本站 /api/ 路径')
    }
    if (path.includes('..') || path.includes('\\')) {
        throw new Error('请求路径不允许包含 .. 或反斜杠')
    }
    return path
}

/** 执行一条原始管理面 API 请求（Dev Tools 用），返回状态码/耗时/响应体。 */
export async function sendConsoleRequest({ method = 'GET', path, body }) {
    const safePath = validateConsolePath(path)
    const verb = String(method || 'GET').toUpperCase()
    const start = typeof performance !== 'undefined' ? performance.now() : Date.now()
    const response = await rawHttp.request({
        method: verb,
        url: safePath,
        data: body,
        headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    })
    const end = typeof performance !== 'undefined' ? performance.now() : Date.now()
    return {
        status: response.status,
        statusText: response.statusText,
        durationMs: Math.round(end - start),
        contentType: response.headers?.['content-type'] || '',
        data: response.data,
    }
}
