import { useEffect, useMemo, useState } from 'react'
import { Button, Card, Input, Select, Space, Table, Tag, Typography } from 'antd'
import { DeleteOutlined, ReloadOutlined, SaveOutlined, SearchOutlined } from '@ant-design/icons'
import dayjs from 'dayjs'
import { EmptyState, ErrorState, SearchInput, TableToolbar } from '@yuku123/z-frontend-common/ui'
import { logApi } from '../services/api.js'

const LEVELS = ['TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR']
const SAVED_KEY = 'z-observer:discover:saved-searches'

const LEVEL_COLOR = {
    ERROR: 'red',
    WARN: 'orange',
    INFO: 'blue',
    DEBUG: 'default',
    TRACE: 'default',
}

function intervalFor(minutes) {
    if (minutes <= 15) return 60000
    if (minutes <= 60) return 300000
    if (minutes <= 360) return 900000
    return 3600000
}

function intervalLabel(ms) {
    if (ms >= 3600000) return `${ms / 3600000}h`
    if (ms >= 60000) return `${ms / 60000}m`
    return `${Math.round(ms / 1000)}s`
}

function loadSaved() {
    try {
        if (typeof localStorage === 'undefined') return []
        const parsed = JSON.parse(localStorage.getItem(SAVED_KEY) || '[]')
        return Array.isArray(parsed) ? parsed : []
    } catch {
        return []
    }
}

/**
 * Discover 风格日志检索页：时间直方图 + 字段侧栏 + 保存的搜索 + 明细下载式展开。
 *
 * <p>时间窗按「最近 N 分钟」这种相对口径给默认值而不是绝对时间戳：
 * 值班的人打开这个页面的意图永远是「刚才发生了什么」。</p>
 */
export default function LogSearchPage() {
    const [keyword, setKeyword] = useState('')
    const [level, setLevel] = useState(undefined)
    const [traceId, setTraceId] = useState('')
    const [fieldFilter, setFieldFilter] = useState(null)
    const [minutes, setMinutes] = useState(15)
    const [bucket, setBucket] = useState(null)
    const [rows, setRows] = useState([])
    const [buckets, setBuckets] = useState([])
    const [fieldStats, setFieldStats] = useState([])
    const [status, setStatus] = useState(null)
    const [loading, setLoading] = useState(false)
    const [error, setError] = useState(null)
    const [saved, setSaved] = useState(loadSaved)
    const [saveName, setSaveName] = useState('')

    function buildParams(st) {
        const params = {}
        const q = (st.keyword || '').trim()
        if (q) params.q = q
        if (st.level) params.level = st.level
        if ((st.traceId || '').trim()) params.traceId = st.traceId.trim()
        if (st.fieldFilter?.key && st.fieldFilter?.value !== undefined) {
            params.field = `${st.fieldFilter.key}=${st.fieldFilter.value}`
        }
        if (st.bucket) {
            params.from = st.bucket.start
            params.to = st.bucket.end
        } else if (st.minutes > 0) {
            const to = Date.now()
            params.from = to - st.minutes * 60 * 1000
            params.to = to
        }
        if (st.minutes > 0) params.interval = intervalFor(st.minutes)
        return params
    }

    async function search(overrides = {}, stateOverrides = {}) {
        setLoading(true)
        setError(null)
        try {
            const st = { keyword, level, traceId, fieldFilter, minutes, bucket, ...stateOverrides }
            const params = { ...buildParams(st), ...overrides }
            // kwOverride 让 Enter 能用「输入框此刻的关键词」查询，不必等防抖回写 state。
            // 用 typeof 兜一层：antd 的 onPressEnter / onClick 会把事件对象当第一个参数传进来。
            if (typeof overrides.q === 'string') {
                if (overrides.q.trim()) params.q = overrides.q.trim()
                else delete params.q
            }
            const [data, statusData, hist, fields] = await Promise.all([
                logApi.search({ ...params, limit: 200 }),
                logApi.status(),
                logApi.histogram(params),
                logApi.fields({ ...params, maxFields: 20, maxValues: 8 }),
            ])
            setRows((Array.isArray(data) ? data : []).map((r, i) => ({ ...r, _rowKey: `${r.timestampMillis}-${i}` })))
            setStatus(statusData)
            setBuckets(Array.isArray(hist) ? hist : [])
            setFieldStats(Array.isArray(fields?.fields) ? fields.fields : [])
        } catch (e) {
            setError(e.message)
            setRows([])
            setBuckets([])
            setFieldStats([])
        } finally {
            setLoading(false)
        }
    }

    useEffect(() => {
        search()
    }, [])

    const maxBucket = useMemo(
        () => buckets.reduce((m, b) => Math.max(m, Number(b.count) || 0), 0),
        [buckets],
    )
    const totalInBuckets = useMemo(
        () => buckets.reduce((s, b) => s + (Number(b.count) || 0), 0),
        [buckets],
    )

    function applySaved(item) {
        const p = item?.params || {}
        setKeyword(p.keyword || '')
        setLevel(p.level)
        setTraceId(p.traceId || '')
        setFieldFilter(p.fieldFilter || null)
        setMinutes(p.minutes || 15)
        setBucket(null)
        search({}, {
            keyword: p.keyword || '', level: p.level, traceId: p.traceId || '',
            fieldFilter: p.fieldFilter || null, minutes: p.minutes || 15, bucket: null,
        })
    }

    function saveCurrent() {
        const name = saveName.trim() || `搜索：${keyword.trim() || level || '全部'}`
        const next = [...saved.filter((s) => s.name !== name), {
            name,
            params: { keyword, level, traceId, fieldFilter, minutes },
        }]
        setSaved(next)
        setSaveName('')
        try {
            localStorage.setItem(SAVED_KEY, JSON.stringify(next))
        } catch {
            // 本地存储不可用时仍保留内存内列表
        }
    }

    function removeSaved(name) {
        const next = saved.filter((s) => s.name !== name)
        setSaved(next)
        try {
            localStorage.setItem(SAVED_KEY, JSON.stringify(next))
        } catch {
            // 忽略
        }
    }

    function filterByField(name, value) {
        if (name === 'level') {
            setLevel(value)
            setBucket(null)
            search({}, { level: value, bucket: null })
            return
        }
        if (name === 'traceId') {
            setTraceId(value)
            setBucket(null)
            search({}, { traceId: value, bucket: null })
            return
        }
        if (name === 'logger') {
            setKeyword(value)
            search({}, { keyword: value })
            return
        }
        const key = name.startsWith('field.') ? name.slice(6) : name
        setFieldFilter({ key, value })
        search({}, { fieldFilter: { key, value } })
    }

    function selectBucket(b) {
        const next = bucket && bucket.start === b.start ? null : { start: b.start, end: b.end }
        setBucket(next)
        search({}, { bucket: next })
    }

    const filterChip = fieldFilter ? (
        <Tag closable onClose={() => { setFieldFilter(null); search({}, { fieldFilter: null }) }}>
            {fieldFilter.key} = {fieldFilter.value}
        </Tag>
    ) : null

    return (
        <Card
            title="日志检索"
            extra={
                <Space>
                    <Button icon={<ReloadOutlined />} onClick={() => search()} loading={loading}>
                        刷新
                    </Button>
                </Space>
            }
        >
            <TableToolbar
                left={
                    <>
                        <SearchInput
                            style={{ width: 280 }}
                            placeholder="关键词，空格分隔为且关系"
                            value={keyword}
                            onChange={setKeyword}
                            onSearch={(v) => search({ q: v })}
                        />
                        <Select
                            style={{ width: 120 }}
                            placeholder="级别"
                            allowClear
                            value={level}
                            onChange={(v) => { setLevel(v); setBucket(null); search({}, { level: v, bucket: null }) }}
                            options={LEVELS.map((l) => ({ label: l, value: l }))}
                        />
                        <Input
                            style={{ width: 220 }}
                            placeholder="traceId（按链路聚类）"
                            value={traceId}
                            onChange={(e) => setTraceId(e.target.value)}
                            onPressEnter={() => search()}
                            allowClear
                        />
                        <Select
                            style={{ width: 140 }}
                            value={minutes}
                            onChange={(v) => { setMinutes(v); setBucket(null); search({}, { minutes: v, bucket: null }) }}
                            options={[5, 15, 60, 360, 1440].map((m) => ({
                                label: `最近 ${m} 分钟`,
                                value: m,
                            }))}
                        />
                        {filterChip}
                    </>
                }
                right={
                    <Button type="primary" icon={<SearchOutlined />} onClick={() => search()} loading={loading}>
                        查询
                    </Button>
                }
            />

            {error && (
                <div style={{ marginBottom: 12 }}>
                    <ErrorState error={error} title="查询失败" onRetry={() => search()} />
                </div>
            )}

            <div style={{ display: 'flex', gap: 16, alignItems: 'flex-start' }}>
                <div style={{ width: 260, flex: '0 0 260px' }}>
                    <Typography.Text strong>字段</Typography.Text>
                    <div style={{ marginTop: 8, maxHeight: 520, overflow: 'auto' }}>
                        {fieldStats.length === 0 && (
                            <Typography.Text type="secondary">当前命中无字段统计</Typography.Text>
                        )}
                        {fieldStats.map((f) => (
                            <div key={f.name} style={{ marginBottom: 10 }}>
                                <div style={{ fontSize: 12, fontWeight: 600 }}>
                                    {f.name} <Typography.Text type="secondary">({f.count})</Typography.Text>
                                </div>
                                {(f.values || []).map((v) => (
                                    <div
                                        key={`${f.name}-${v.value}`}
                                        onClick={() => filterByField(f.name, v.value)}
                                        style={{
                                            display: 'flex', justifyContent: 'space-between', cursor: 'pointer',
                                            padding: '2px 6px', borderRadius: 4, fontSize: 12,
                                        }}
                                        title={`按 ${f.name}=${v.value} 过滤`}
                                    >
                                        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                                            {v.value}
                                        </span>
                                        <Typography.Text type="secondary" style={{ marginLeft: 6 }}>
                                            {v.count}
                                        </Typography.Text>
                                    </div>
                                ))}
                            </div>
                        ))}
                    </div>
                    <div style={{ marginTop: 12, borderTop: '1px solid #f0f0f0', paddingTop: 10 }}>
                        <Typography.Text strong>保存的搜索</Typography.Text>
                        <Space.Compact style={{ width: '100%', marginTop: 6 }}>
                            <Input
                                size="small"
                                placeholder="名称"
                                value={saveName}
                                onChange={(e) => setSaveName(e.target.value)}
                                onPressEnter={saveCurrent}
                            />
                            <Button size="small" icon={<SaveOutlined />} onClick={saveCurrent} />
                        </Space.Compact>
                        {saved.map((s) => (
                            <div key={s.name} style={{ display: 'flex', alignItems: 'center', marginTop: 4 }}>
                                <Button type="link" size="small" style={{ padding: 0, flex: 1, textAlign: 'left' }}
                                    onClick={() => applySaved(s)}>
                                    {s.name}
                                </Button>
                                <Button size="small" type="text" icon={<DeleteOutlined />}
                                    onClick={() => removeSaved(s.name)} />
                            </div>
                        ))}
                    </div>
                </div>

                <div style={{ flex: 1, minWidth: 0 }}>
                    <div style={{ marginBottom: 12 }}>
                        <div style={{ display: 'flex', alignItems: 'flex-end', height: 96, gap: 2,
                            background: '#fafafa', padding: '8px 8px 0', borderRadius: 4 }}>
                            {buckets.length === 0 && (
                                <Typography.Text type="secondary" style={{ margin: 'auto' }}>
                                    当前时间窗没有日志
                                </Typography.Text>
                            )}
                            {buckets.map((b) => (
                                <div
                                    key={b.start}
                                    title={`${dayjs(b.start).format('MM-DD HH:mm:ss')} · ${b.count} 条 ${
                                        JSON.stringify(b.byLevel || {})
                                    }`}
                                    onClick={() => selectBucket(b)}
                                    style={{
                                        flex: 1, minWidth: 3,
                                        height: `${maxBucket ? Math.max(4, (b.count / maxBucket) * 100) : 4}%`,
                                        background: bucket && bucket.start === b.start ? '#1677ff' : '#91caff',
                                        borderRadius: '2px 2px 0 0', cursor: 'pointer',
                                    }}
                                />
                            ))}
                        </div>
                        <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12,
                            color: '#888', marginTop: 4 }}>
                            <span>{buckets.length ? dayjs(buckets[0].start).format('MM-DD HH:mm') : '-'}</span>
                            <span>命中 {totalInBuckets} 条 · 每桶 {intervalLabel(intervalFor(minutes))}
                                {bucket ? ` · 已锁定 ${dayjs(bucket.start).format('HH:mm:ss')}` : ''}</span>
                            <span>{buckets.length
                                ? dayjs(buckets[buckets.length - 1].end).format('MM-DD HH:mm') : '-'}</span>
                        </div>
                    </div>

                    <Table
                        rowKey="_rowKey"
                        size="small"
                        loading={loading}
                        dataSource={rows}
                        scroll={{ x: 1100 }}
                        expandable={{
                            expandedRowRender: (r) => (
                                <div style={{ fontSize: 12 }}>
                                    <div style={{ whiteSpace: 'pre-wrap', marginBottom: 6 }}>{r.message}</div>
                                    <pre style={{ margin: 0, maxHeight: 180, overflow: 'auto' }}>
                                        {JSON.stringify({ level: r.level, logger: r.logger, thread: r.thread,
                                            traceId: r.traceId, spanId: r.spanId, fields: r.fields }, null, 2)}
                                    </pre>
                                </div>
                            ),
                        }}
                        // 服务端检索由后端过滤，本页一次取回 limit=200 条后做端侧分页。
                        pagination={{
                            pageSize: 50,
                            showSizeChanger: true,
                            pageSizeOptions: ['10', '20', '50', '100', '200'],
                            showTotal: (total) => `共 ${total} 条`,
                        }}
                        locale={{
                            emptyText: (
                                <EmptyState
                                    title="没有匹配的日志"
                                    description="放宽关键词或扩大时间窗再查一次"
                                    size="sm"
                                />
                            ),
                        }}
                        columns={[
                            {
                                title: '时间',
                                dataIndex: 'timestampMillis',
                                width: 170,
                                render: (v) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss.SSS') : '-'),
                            },
                            {
                                title: '级别',
                                dataIndex: 'level',
                                width: 90,
                                render: (v) => <Tag color={LEVEL_COLOR[v]}>{v}</Tag>,
                            },
                            { title: '线程', dataIndex: 'thread', width: 120 },
                            { title: 'logger', dataIndex: 'logger', width: 220, ellipsis: true },
                            { title: '消息', dataIndex: 'message', ellipsis: true },
                            {
                                title: 'traceId',
                                dataIndex: 'traceId',
                                width: 200,
                                ellipsis: true,
                                render: (v) =>
                                    v ? <Typography.Text copyable={{ text: v }}>{v}</Typography.Text> : '-',
                            },
                        ]}
                    />
                </div>
            </div>

            {status && (
                <Typography.Text type="secondary" style={{ display: 'block', marginTop: 12 }}>
                    在库 {status.liveLogs} 条，累计淘汰 {status.evictedLogs} 条
                </Typography.Text>
            )}
        </Card>
    )
}
