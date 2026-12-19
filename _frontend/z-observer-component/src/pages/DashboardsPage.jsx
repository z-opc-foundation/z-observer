import { useEffect, useMemo, useState } from 'react'
import { Alert, Button, Card, Input, InputNumber, Select, Space, Tag, Typography } from 'antd'
import { DeleteOutlined, PlusOutlined, ReloadOutlined, SaveOutlined } from '@ant-design/icons'
import { dashboardsApi, logApi, metricApi } from '../services/api.js'

const PANEL_TYPES = [
    { value: 'metric', label: '指标（PromQL）' },
    { value: 'logs_histogram', label: '日志时间直方图' },
    { value: 'logs_count', label: '日志计数' },
]
const REFRESH_OPTIONS = [
    { value: 0, label: '不自动刷新' },
    { value: 15000, label: '15 秒' },
    { value: 30000, label: '30 秒' },
    { value: 60000, label: '60 秒' },
]
const LEVELS = ['TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR']

const EMPTY_DASHBOARD = { id: null, title: '新看板', refreshIntervalMs: 30000, panels: [] }

function intervalFor(minutes) {
    if (minutes <= 15) return 60000
    if (minutes <= 60) return 300000
    if (minutes <= 360) return 900000
    return 3600000
}

function labelsText(labels) {
    return Object.entries(labels || {}).map(([k, v]) => `${k}=${v}`).join(', ') || 'series'
}

function seriesKey(labels) {
    return JSON.stringify(Object.entries(labels || {}).sort(([a], [b]) => a.localeCompare(b)))
}

function MiniLine({ points }) {
    if (!points || points.length === 0) return null
    const values = points.map((p) => p.value)
    const min = Math.min(...values)
    const max = Math.max(...values)
    const span = max - min || 1
    const width = 240
    const height = 48
    const coords = points.map((p, i) => {
        const x = points.length === 1 ? width / 2 : (i / (points.length - 1)) * width
        const y = height - 4 - ((p.value - min) / span) * (height - 8)
        return `${x.toFixed(1)},${y.toFixed(1)}`
    })
    return (
        <svg viewBox={`0 0 ${width} ${height}`} style={{ width: '100%', height: 48, display: 'block' }}>
            <polyline fill="none" stroke="#1677ff" strokeWidth="2" points={coords.join(' ')} />
        </svg>
    )
}

function MetricPanelBody({ panel, refreshTick }) {
    const [series, setSeries] = useState([])
    const [error, setError] = useState(null)
    const [loading, setLoading] = useState(false)
    const minutes = panel.minutes || 30

    useEffect(() => {
        let cancelled = false
        async function run() {
            setLoading(true)
            setError(null)
            try {
                const to = Date.now()
                const from = to - minutes * 60 * 1000
                const step = minutes <= 60 ? 60000 : 300000
                const rows = await metricApi.range(panel.promql || 'up', from, to, step)
                if (cancelled) return
                const grouped = new Map()
                for (const r of Array.isArray(rows) ? rows : []) {
                    const key = seriesKey(r.labels)
                    if (!grouped.has(key)) grouped.set(key, { key, labels: r.labels || {}, points: [] })
                    grouped.get(key).points.push({ value: Number(r.value), t: r.timestampMillis })
                }
                const list = [...grouped.values()].map((s) => {
                    s.points.sort((a, b) => a.t - b.t)
                    const sortedVals = s.points.map((p) => p.value)
                    return {
                        ...s,
                        latest: sortedVals[sortedVals.length - 1],
                        min: Math.min(...sortedVals),
                        max: Math.max(...sortedVals),
                    }
                })
                setSeries(list)
            } catch (e) {
                if (!cancelled) {
                    setError(e.message)
                    setSeries([])
                }
            } finally {
                if (!cancelled) setLoading(false)
            }
        }
        run()
        return () => { cancelled = true }
    }, [panel.promql, minutes, refreshTick])

    if (error) return <Alert type="warning" showIcon message="查询失败" description={error} />
    if (loading && series.length === 0) return <Typography.Text type="secondary">加载中…</Typography.Text>
    if (series.length === 0) return <Typography.Text type="secondary" data-testid="panel-empty">无数据</Typography.Text>
    return (
        <Space direction="vertical" style={{ width: '100%' }} size={8}>
            {series.slice(0, 8).map((s) => (
                <div key={s.key} data-testid="metric-series">
                    <Space wrap size={4} style={{ marginBottom: 4 }}>
                        <Tag color="blue">{labelsText(s.labels)}</Tag>
                        <Typography.Text strong>{Number.isNaN(s.latest) ? 'NaN' : s.latest}</Typography.Text>
                        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                            min {Number.isNaN(s.min) ? 'NaN' : s.min} / max {Number.isNaN(s.max) ? 'NaN' : s.max}
                        </Typography.Text>
                    </Space>
                    <MiniLine points={s.points} />
                </div>
            ))}
        </Space>
    )
}

function LogsPanelBody({ panel, refreshTick }) {
    const [buckets, setBuckets] = useState([])
    const [error, setError] = useState(null)
    const [loading, setLoading] = useState(false)
    const minutes = panel.minutes || 15

    useEffect(() => {
        let cancelled = false
        async function run() {
            setLoading(true)
            setError(null)
            try {
                const to = Date.now()
                const params = {
                    from: to - minutes * 60 * 1000,
                    to,
                    interval: intervalFor(minutes),
                }
                if ((panel.q || '').trim()) params.q = panel.q.trim()
                if (panel.level) params.level = panel.level
                const hist = await logApi.histogram(params)
                if (!cancelled) setBuckets(Array.isArray(hist) ? hist : [])
            } catch (e) {
                if (!cancelled) {
                    setError(e.message)
                    setBuckets([])
                }
            } finally {
                if (!cancelled) setLoading(false)
            }
        }
        run()
        return () => { cancelled = true }
    }, [panel.q, panel.level, minutes, refreshTick])

    const total = useMemo(() => buckets.reduce((sum, b) => sum + (b.count || 0), 0), [buckets])
    const maxCount = useMemo(() => Math.max(1, ...buckets.map((b) => b.count || 0)), [buckets])

    if (error) return <Alert type="warning" showIcon message="查询失败" description={error} />
    if (panel.type === 'logs_count') {
        return (
            <div>
                <Typography.Title level={2} style={{ margin: 0 }} data-testid="logs-count-value">
                    {total}
                </Typography.Title>
                <Typography.Text type="secondary">
                    最近 {minutes} 分钟{panel.q ? `，关键词「${panel.q}」` : ''}{panel.level ? `，级别 ${panel.level}` : ''}
                </Typography.Text>
            </div>
        )
    }
    if (loading && buckets.length === 0) return <Typography.Text type="secondary">加载中…</Typography.Text>
    return (
        <div>
            <Space style={{ marginBottom: 8 }} wrap>
                <Tag color="blue">总计 {total} 条</Tag>
                <Typography.Text type="secondary">最近 {minutes} 分钟</Typography.Text>
            </Space>
            {buckets.length === 0 ? (
                <Typography.Text type="secondary" data-testid="panel-empty">该时间窗内没有日志</Typography.Text>
            ) : (
                <div style={{ display: 'flex', alignItems: 'flex-end', gap: 2, height: 96, overflowX: 'auto' }}>
                    {buckets.map((b) => (
                        <div
                            key={b.start}
                            title={`${new Date(b.start).toLocaleTimeString()} · ${b.count} 条`}
                            style={{
                                flex: '1 0 8px',
                                minWidth: 8,
                                height: `${Math.max(4, Math.round(((b.count || 0) / maxCount) * 96))}px`,
                                background: '#1677ff',
                                borderRadius: 2,
                            }}
                        />
                    ))}
                </div>
            )}
        </div>
    )
}

function DashboardPanel({ panel, index, refreshTick, onRemove }) {
    const typeLabel = PANEL_TYPES.find((t) => t.value === panel.type)?.label || panel.type
    return (
        <Card
            data-testid={`dashboard-panel-${index}`}
            size="small"
            title={
                <Space>
                    <span>{panel.title}</span>
                    <Tag>{typeLabel}</Tag>
                </Space>
            }
            extra={
                <Button
                    size="small"
                    danger
                    type="text"
                    icon={<DeleteOutlined />}
                    data-testid={`dashboard-panel-remove-${index}`}
                    onClick={() => onRemove(panel.id)}
                />
            }
        >
            {panel.type === 'metric' ? (
                <MetricPanelBody panel={panel} refreshTick={refreshTick} />
            ) : (
                <LogsPanelBody panel={panel} refreshTick={refreshTick} />
            )}
        </Card>
    )
}

/** Kibana 式保存的看板：面板组合指标查询与日志图表，服务端持久化共享。 */
export default function DashboardsPage() {
    const [dashboards, setDashboards] = useState([])
    const [dashboard, setDashboard] = useState(EMPTY_DASHBOARD)
    const [loading, setLoading] = useState(false)
    const [saving, setSaving] = useState(false)
    const [error, setError] = useState(null)
    const [notice, setNotice] = useState(null)
    const [refreshTick, setRefreshTick] = useState(0)
    const [draft, setDraft] = useState({
        type: 'metric', title: '', promql: 'up', q: '', level: undefined, minutes: 15,
    })

    async function reloadList(preferId) {
        try {
            const list = await dashboardsApi.list()
            const arr = Array.isArray(list) ? list : []
            setDashboards(arr)
            if (preferId) {
                const found = arr.find((d) => d.id === preferId)
                if (found) setDashboard(found)
            } else if (arr.length > 0 && !arr.some((d) => d.id === dashboard.id)) {
                setDashboard(arr[0])
            }
        } catch (e) {
            setError(e.message)
        }
    }

    useEffect(() => {
        reloadList()
    }, [])

    useEffect(() => {
        if (!dashboard.refreshIntervalMs || dashboard.refreshIntervalMs <= 0) return undefined
        const timer = setInterval(() => setRefreshTick((x) => x + 1), dashboard.refreshIntervalMs)
        return () => clearInterval(timer)
    }, [dashboard.refreshIntervalMs, dashboard.id])

    async function save() {
        if (!dashboard.title.trim()) {
            setError('看板标题必填')
            return
        }
        setSaving(true)
        setError(null)
        setNotice(null)
        try {
            const saved = await dashboardsApi.save({
                id: dashboard.id,
                title: dashboard.title.trim(),
                refreshIntervalMs: dashboard.refreshIntervalMs || 0,
                panels: dashboard.panels || [],
            })
            setDashboard(saved)
            const list = await dashboardsApi.list()
            setDashboards(Array.isArray(list) ? list : [])
            setNotice(`已保存看板「${saved.title}」`)
        } catch (e) {
            setError(e.message)
        } finally {
            setSaving(false)
        }
    }

    async function removeCurrent() {
        setError(null)
        setNotice(null)
        if (!dashboard.id) {
            setDashboard(EMPTY_DASHBOARD)
            return
        }
        try {
            await dashboardsApi.remove(dashboard.id)
            const list = await dashboardsApi.list()
            const arr = Array.isArray(list) ? list : []
            setDashboards(arr)
            setDashboard(arr.length > 0 ? arr[0] : EMPTY_DASHBOARD)
            setNotice('已删除看板')
        } catch (e) {
            setError(e.message)
        }
    }

    function addPanel() {
        if (!draft.title.trim()) {
            setError('面板标题必填')
            return
        }
        if (draft.type === 'metric' && !draft.promql.trim()) {
            setError('指标面板需要 PromQL')
            return
        }
        const panel = {
            id: `p-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
            type: draft.type,
            title: draft.title.trim(),
            minutes: draft.minutes || 15,
        }
        if (draft.type === 'metric') {
            panel.promql = draft.promql.trim()
            panel.minutes = draft.minutes || 30
        } else {
            panel.q = (draft.q || '').trim()
            panel.level = draft.level
        }
        setDashboard({ ...dashboard, panels: [...(dashboard.panels || []), panel] })
        setDraft({ ...draft, title: '' })
        setError(null)
    }

    function removePanel(panelId) {
        setDashboard({
            ...dashboard,
            panels: (dashboard.panels || []).filter((p) => p.id !== panelId),
        })
    }

    return (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <Card
                title="Dashboards 看板"
                extra={
                    <Space wrap>
                        <Select
                            data-testid="dashboards-select"
                            style={{ minWidth: 200 }}
                            placeholder="选择已保存看板"
                            value={dashboard.id || undefined}
                            onChange={(id) => {
                                const found = dashboards.find((d) => d.id === id)
                                if (found) {
                                    setDashboard(found)
                                    setError(null)
                                    setNotice(null)
                                }
                            }}
                            options={dashboards.map((d) => ({ value: d.id, label: d.title }))}
                        />
                        <Button
                            data-testid="dashboards-new"
                            onClick={() => {
                                setDashboard(EMPTY_DASHBOARD)
                                setError(null)
                                setNotice(null)
                            }}
                        >
                            新建看板
                        </Button>
                        <Button
                            data-testid="dashboards-refresh-now"
                            icon={<ReloadOutlined />}
                            onClick={() => setRefreshTick((x) => x + 1)}
                        >
                            刷新
                        </Button>
                        <Button
                            type="primary"
                            data-testid="dashboards-save"
                            icon={<SaveOutlined />}
                            loading={saving}
                            onClick={save}
                        >
                            保存看板
                        </Button>
                        <Button
                            danger
                            data-testid="dashboards-delete"
                            icon={<DeleteOutlined />}
                            onClick={removeCurrent}
                        >
                            删除
                        </Button>
                    </Space>
                }
            >
                <Space wrap style={{ marginBottom: 12 }}>
                    <Typography.Text>标题</Typography.Text>
                    <Input
                        data-testid="dashboards-title"
                        style={{ width: 260 }}
                        value={dashboard.title}
                        onChange={(e) => setDashboard({ ...dashboard, title: e.target.value })}
                        placeholder="看板标题"
                    />
                    <Typography.Text>自动刷新</Typography.Text>
                    <Select
                        data-testid="dashboards-refresh"
                        style={{ width: 150 }}
                        value={dashboard.refreshIntervalMs || 0}
                        onChange={(v) => setDashboard({ ...dashboard, refreshIntervalMs: v })}
                        options={REFRESH_OPTIONS}
                    />
                </Space>
                {error && (
                    <Alert
                        type="error"
                        showIcon
                        style={{ marginBottom: 12 }}
                        message="操作失败"
                        description={error}
                        data-testid="dashboards-error"
                    />
                )}
                {notice && (
                    <Alert
                        type="success"
                        showIcon
                        style={{ marginBottom: 12 }}
                        message={notice}
                        data-testid="dashboards-notice"
                    />
                )}

                <Card type="inner" title="添加面板" size="small">
                    <Space wrap>
                        <Input
                            data-testid="panel-title"
                            style={{ width: 180 }}
                            placeholder="面板标题"
                            value={draft.title}
                            onChange={(e) => setDraft({ ...draft, title: e.target.value })}
                        />
                        <Select
                            data-testid="panel-type"
                            style={{ width: 190 }}
                            value={draft.type}
                            onChange={(v) => setDraft({ ...draft, type: v })}
                            options={PANEL_TYPES}
                        />
                        {draft.type === 'metric' ? (
                            <Input
                                data-testid="panel-promql"
                                style={{ width: 320 }}
                                placeholder="PromQL，例如 up"
                                value={draft.promql}
                                onChange={(e) => setDraft({ ...draft, promql: e.target.value })}
                            />
                        ) : (
                            <>
                                <Input
                                    data-testid="panel-q"
                                    style={{ width: 220 }}
                                    placeholder="日志关键词（可选）"
                                    value={draft.q}
                                    onChange={(e) => setDraft({ ...draft, q: e.target.value })}
                                />
                                <Select
                                    data-testid="panel-level"
                                    style={{ width: 130 }}
                                    allowClear
                                    placeholder="级别"
                                    value={draft.level}
                                    onChange={(v) => setDraft({ ...draft, level: v })}
                                    options={LEVELS.map((l) => ({ value: l, label: l }))}
                                />
                            </>
                        )}
                        <InputNumber
                            data-testid="panel-minutes"
                            min={1}
                            max={1440}
                            value={draft.minutes}
                            onChange={(v) => setDraft({ ...draft, minutes: v || 15 })}
                            addonAfter="分钟"
                        />
                        <Button
                            type="primary"
                            icon={<PlusOutlined />}
                            data-testid="panel-add"
                            onClick={addPanel}
                        >
                            添加面板
                        </Button>
                    </Space>
                </Card>
            </Card>

            {(dashboard.panels || []).length === 0 ? (
                <Card>
                    <Typography.Text type="secondary" data-testid="dashboards-empty">
                        还没有面板。在上方添加指标或日志面板，然后保存看板。
                    </Typography.Text>
                </Card>
            ) : (
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(360px, 1fr))', gap: 16 }}>
                    {dashboard.panels.map((panel, i) => (
                        <DashboardPanel
                            key={panel.id || i}
                            panel={panel}
                            index={i}
                            refreshTick={refreshTick}
                            onRemove={removePanel}
                        />
                    ))}
                </div>
            )}
        </Space>
    )
}
