import { useState } from 'react'
import { Alert, Button, Card, Input, Select, Space, Tag, Typography } from 'antd'
import { PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons'
import { sendConsoleRequest, validateConsolePath } from '../services/api.js'

const HISTORY_KEY = 'z-observer:devtools:history'
const METHODS = ['GET', 'POST', 'PUT', 'DELETE']
const TEMPLATES = [
    {
        name: '日志检索',
        method: 'GET',
        path: '/api/logs?limit=20',
        body: '',
    },
    {
        name: '日志时间直方图',
        method: 'GET',
        path: '/api/logs/histogram?interval=60000',
        body: '',
    },
    {
        name: '查询告警规则',
        method: 'GET',
        path: '/api/rules',
        body: '',
    },
    {
        name: '写入测试日志',
        method: 'POST',
        path: '/api/logs/ingest',
        body: '{\n  "events": [\n    {"level": "INFO", "message": "hello from dev tools"}\n  ]\n}',
    },
    {
        name: '指标即时查询',
        method: 'GET',
        path: '/api/metrics/query?promql=up',
        body: '',
    },
]

function loadHistory() {
    try {
        if (typeof localStorage === 'undefined') return []
        const parsed = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]')
        return Array.isArray(parsed) ? parsed : []
    } catch {
        return []
    }
}

function formatBody(data) {
    if (data === null || data === undefined) return ''
    if (typeof data === 'string') return data
    try {
        return JSON.stringify(data, null, 2)
    } catch {
        return String(data)
    }
}

/** Kibana Dev Tools 风格控制台：直接对管理面 REST API 发请求并查看原始响应。 */
export default function DevToolsPage() {
    const [method, setMethod] = useState('GET')
    const [path, setPath] = useState('/api/logs?limit=20')
    const [body, setBody] = useState('')
    const [sending, setSending] = useState(false)
    const [error, setError] = useState(null)
    const [result, setResult] = useState(null)
    const [history, setHistory] = useState(loadHistory)

    function applyTemplate(tpl) {
        setMethod(tpl.method)
        setPath(tpl.path)
        setBody(tpl.body)
        setError(null)
    }

    async function send() {
        setError(null)
        let safePath
        try {
            safePath = validateConsolePath(path)
        } catch (e) {
            setError(e.message)
            return
        }
        let parsedBody
        if (body.trim() && method !== 'GET') {
            try {
                parsedBody = JSON.parse(body)
            } catch (e) {
                setError('请求体不是合法 JSON: ' + e.message)
                return
            }
        }
        setSending(true)
        const started = Date.now()
        try {
            const resp = await sendConsoleRequest({ method, path: safePath, body: parsedBody })
            const entry = {
                method,
                path: safePath,
                body,
                status: resp.status,
                at: started,
            }
            const nextHistory = [entry, ...history].slice(0, 20)
            setHistory(nextHistory)
            try {
                localStorage.setItem(HISTORY_KEY, JSON.stringify(nextHistory))
            } catch {
                // localStorage 不可用时仅保留内存历史
            }
            setResult(resp)
        } catch (e) {
            setError(e?.message || '请求失败')
            setResult(null)
        } finally {
            setSending(false)
        }
    }

    return (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <Card
                title="Dev Tools 控制台"
                extra={
                    <Space wrap>
                        {TEMPLATES.map((tpl) => (
                            <Button
                                key={tpl.name}
                                size="small"
                                data-testid={`devtools-template-${tpl.name}`}
                                onClick={() => applyTemplate(tpl)}
                            >
                                {tpl.name}
                            </Button>
                        ))}
                    </Space>
                }
            >
                <Space.Compact style={{ width: '100%', marginBottom: 12 }}>
                    <Select
                        data-testid="devtools-method"
                        value={method}
                        style={{ width: 110 }}
                        onChange={setMethod}
                        options={METHODS.map((m) => ({ value: m, label: m }))}
                    />
                    <Input
                        data-testid="devtools-path"
                        value={path}
                        onChange={(e) => setPath(e.target.value)}
                        onPressEnter={send}
                        placeholder="例如 /api/logs?limit=20"
                    />
                    <Button
                        type="primary"
                        icon={<PlayCircleOutlined />}
                        loading={sending}
                        onClick={send}
                        data-testid="devtools-send"
                    >
                        发送
                    </Button>
                </Space.Compact>
                <Input.TextArea
                    data-testid="devtools-body"
                    rows={6}
                    value={body}
                    onChange={(e) => setBody(e.target.value)}
                    placeholder="请求体 JSON（GET 不需要）"
                    style={{ fontFamily: 'monospace' }}
                />
                <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
                    只允许请求本站 /api 路径；管理令牌由当前连接自动携带，不会发送到外部地址。
                </Typography.Paragraph>
                {error && (
                    <Alert
                        type="error"
                        showIcon
                        style={{ marginTop: 12 }}
                        message="请求失败"
                        description={error}
                        data-testid="devtools-error"
                    />
                )}
            </Card>

            <Card
                title="响应"
                extra={
                    result && (
                        <Space>
                            <Tag
                                color={result.status >= 200 && result.status < 300 ? 'green' : 'red'}
                                data-testid="devtools-status"
                            >
                                {result.status} {result.statusText}
                            </Tag>
                            <Tag data-testid="devtools-duration">{result.durationMs} ms</Tag>
                            {result.contentType && <Tag>{result.contentType}</Tag>}
                        </Space>
                    )
                }
            >
                {!result && !error && (
                    <Typography.Text type="secondary">发送请求后在这里查看状态码与响应体。</Typography.Text>
                )}
                {result && (
                    <pre
                        data-testid="devtools-response"
                        style={{
                            margin: 0,
                            maxHeight: 480,
                            overflow: 'auto',
                            whiteSpace: 'pre-wrap',
                            wordBreak: 'break-word',
                        }}
                    >
                        {formatBody(result.data)}
                    </pre>
                )}
            </Card>

            <Card
                title="请求历史"
                extra={
                    history.length > 0 && (
                        <Button
                            size="small"
                            icon={<ReloadOutlined />}
                            onClick={() => {
                                setHistory([])
                                try {
                                    localStorage.removeItem(HISTORY_KEY)
                                } catch {
                                    // ignore
                                }
                            }}
                        >
                            清空
                        </Button>
                    )
                }
            >
                {history.length === 0 ? (
                    <Typography.Text type="secondary">暂无历史请求。</Typography.Text>
                ) : (
                    <Space direction="vertical" style={{ width: '100%' }}>
                        {history.map((h, i) => (
                            <Space key={`${h.at}-${i}`} wrap>
                                <Tag color={h.status >= 200 && h.status < 300 ? 'green' : 'red'}>
                                    {h.status}
                                </Tag>
                                <Tag>{h.method}</Tag>
                                <Button
                                    type="link"
                                    size="small"
                                    style={{ padding: 0 }}
                                    onClick={() => {
                                        setMethod(h.method)
                                        setPath(h.path)
                                        setBody(h.body || '')
                                        setError(null)
                                    }}
                                >
                                    {h.path}
                                </Button>
                                <Typography.Text type="secondary">
                                    {new Date(h.at).toLocaleTimeString()}
                                </Typography.Text>
                            </Space>
                        ))}
                    </Space>
                )}
            </Card>
        </Space>
    )
}
