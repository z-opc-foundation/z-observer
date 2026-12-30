# z-observer 可观测性域

指标 / 日志 / 链路 + 告警引擎。回答「系统自己好不好」的那一层。

## 与第三方 Prometheus / Grafana 共存，是有意为之

**这不是「还没空自研 TSDB」的临时状态，是定下来的边界。**

- z-observer **不自建时序存储**。指标查询直读 z-env 里已经在跑的 Prometheus 本体。
- 过渡期与第三方 Prometheus / Grafana 并存。两者不冲突：采集面与告警面收归自研，
  存储面继续用现成的。
- 终态是 Grafana 仍然能读 z-observer 暴露的指标（保持 text format 兼容），
  也就是说 **z-observer 的 exposition 一直是 Prometheus 格式**，不是私有格式。
  自研轻 TSDB 是 M4 的可选项，不是主线 —— 降采样 / compaction / retention
  三件事每一件都够吃数周，而 M1 并不需要它们。

真正的断层从来不是「时序库」，而是「采集面 + 规则评估 + 告警出口」没有人回答。
z-env 编排的那套第三方监控栈是**被部署的第三方**，不是组织资产：
`z-mq` 的 `BrokerMetrics.toPrometheusFormat()` 零调用方、`z-rpc` 全仓无 exporter、
`z-graph` README 自陈 Prometheus 文本格式未实现。z-observer 补的就是这一段。

## 基本信息

| 项 | 值 |
|---|---|
| 父项目 | `io.github.yuku123:z-boot-parent:1.2.2`（中央仓已发的最新版） |
| 本仓坐标 | `io.github.yuku123:z-observer{,-core,-starter,-admin}:1.0.0`（根 pom 字面 version，无 `${revision}`） |
| 发布状态 | **未发中央** —— 2026-10-22 实测 `z-observer` / `-core` / `-starter` 三个坐标在中央仓均无构件 ⇒ 消费方拉不到，须先 `mvn install` 或等发中央 |
| admin | 独立宿主进程（`z-observer-admin`），HTTP 8080 + 采集口 14300 + 自指标 9100；看板是 `_frontend/` 里的 vite 应用 |

⚠ **父项目版本是现读的，挂之前先确认目标版本在中央仓上真的存在**：
`curl -sI https://repo1.maven.org/maven2/io/github/yuku123/z-boot-parent/<版本>/z-boot-parent-<版本>.pom`
本地 z-boot 仓的父项目火车头已抬到 1.1.2，但那一版**未发中央**（两个公共镜像实测 404，
本机 ~/.m2 里那份是本地 install 出来的）⇒ 挂了它，clean 机直接构建失败。
本仓因此挂 1.1.1；抬 parent 属发布动作，不在本仓改。

## 模块

| 模块 | 职责 |
|---|---|
| `z-observer-core` | 协议契约 + 模型 + 指标类型。零 Spring 依赖，业务侧与收端共用同一份 span/log 结构。 |
| `z-observer-starter` | 进程内 SDK：指标埋点与暴露、log4j2 Appender（日志自动补 traceId/spanId）、显式 Trace API、入站 `traceparent`/`X-Gray-Tag` 传播过滤器。业务进程引入这一个包。 |
| `z-observer-admin` | 收端：Netty 收日志/span、落存储、指标查询适配、规则引擎、告警出口、REST、看板。 |
| `_frontend/` | 看板（component 页面层 + suit 运行壳）。M2 收口进 z-opc 运维中心子区。 |

## 接入一个业务进程

```xml
<dependency>
  <groupId>io.github.yuku123</groupId>
  <artifactId>z-observer-starter</artifactId>
</dependency>
```

埋点、log4j2 上报、trace 三件事都由 starter 自动装配：应用自己的日志会被
Appender 批量送到收端，业务代码不需要为「可观测」写任何胶水代码。

显式链路（组织风格是显式代码，不走字节码增强）。`Tracer` 是实例，
持有上下文传播与上报，由 starter 注入；`Span` 可当作 try-with-resources 用：

```java
Span span = tracer.startRoot("order.create", SpanData.SpanKind.SERVER);
span.attribute("orderId", orderId);
try {
    ...
} finally {
    span.end();
}
```

## 指标口径

统一前缀 `z_observer_`。common tags 由各应用在
`z.observer.metrics.common-tags` 里声明，装配时统一挂到每条时序上
（本仓不硬编码 app/instance/env —— 各应用的命名口径不一样，由应用自己定）。

只发 classic histogram —— 自定义 bucket 那套在跨进程聚合时的合并语义不明确，
收益不抵成本。基数超限的时序注册会被拒绝并计进
`z_observer_series_rejected_total`，不会静默膨胀。

**暴露面是 starter 自己挂的 servlet，路径与 actuator 对齐：`/actuator/prometheus`，
但不吃 actuator。** 这两件事同时成立，别把它们拆开理解：

- 不引 actuator：观测 SDK 不该强迫消费方引入 actuator —— 它是可选能力，不是运行前提。
  引了就把「为了被观测」变成「为了用 SDK 必须先装一整套 actuator」。
- 不改路径：采方（Prometheus / z-env）按 `/actuator/prometheus` 配一份就够，
  不因为本 SDK 改配置。

代价是**同一个路径上不要再引 actuator**。同时存在时谁先注册谁赢，另一套指标静默不见，
而现象是"JVM 指标没了""进程内存不涨了"这种完全不像版本冲突的形状 —— 排查成本极高。
需要 JVM/HTTP 层面的指标时，要么走 actuator 的另一组路径，要么在本 SDK 里补，
但**不能两条都挂在 `/actuator/prometheus`**。

> 上面这条约束说的是 **SDK 侧**（`z-observer-starter`）不引 actuator。
> **收端宿主**（`z-observer-admin`）另有一份 actuator，只为暴露 `/actuator/health`
> 这条组织通用的存活口径（暴露面钉死 `health,info`，`show-details: never` ⇒
> 免鉴权响应体只有 `{"status":"UP"}`）。它挂在 `/actuator/health`，
> 与 SDK 的 `/actuator/prometheus` 不是同一条路径，两边不冲突。

## 链路贯通（traceparent 三处缝）

W3C `traceparent` 与 `X-Gray-Tag` 的传播收口在 `z-observer-core` 的 `TracePropagation`：

- **入站**：`TracePropagationFilter`（starter 自动装配，`z.observer.trace.enabled` 默认 `true`，
  仅 servlet 应用）解析 `traceparent`/`X-Gray-Tag`，续接上游 traceId、生成本段 spanId，
  绑定到 z-util 的 `TraceContextHolder` 与 `GrayContext`（同时写 MDC `traceId`/`spanId`/`grayTag`），
  有 `Tracer` 时经 `Tracer.startInbound(...)` 产出 SERVER span 并上报（异常记 `ERROR`）；
  请求结束在 `finally` 恢复线程上下文。
- **日志**：`ObserverLogAppender.convert(...)` 从 MDC 取 `traceId`/`spanId` 填入日志事件，
  无 MDC 时回退到当前 observer `Span`，日志与链路可直接关联。
- **出站**：`TracePropagation.injectHeaders(...)` 按当前上下文写出 `traceparent` 与灰度标签；
  线程池跨线程传播走 `TraceContext.wrap(...)` / `TraceContext.propagating(...)`，同步携带 observer span、
  z-util trace 与灰度标签。

## 日志与链路

传输走 Netty 私有 JSON 协议（D5，一步到位，不做 HTTP 批量过渡，省掉一整段迁移债）。
日志检索是 ES 式全文倒排，自研实现（D3），中文按 unigram + bigram 建索引，
无需分词器。链路由后端组树，前端只渲染不重算 —— 避免出现第二份真相。

日志面同时提供 Elasticsearch/Kibana Discover 风格能力：
- `POST /api/logs/ingest` 接受 HTTP JSON 写入（LogBatch `{events:[...]}`、事件数组或单条事件），
  供 z-beat 的 HTTP 输出与 z-etl HTTP 汇接入；
- `GET /api/logs/histogram` 按 `interval` 毫秒返回非空时间桶（含 `count` 与 `byLevel`）；
- `GET /api/logs/fields` 返回命中日志的字段计数与 Top 值，供 Discover 侧栏点击过滤；
- 看板日志页集成时间直方图、字段侧栏、明细展开与浏览器本地保存的搜索。
- `GET /api/audit` 查看管理面最近审计：所有非 GET/HEAD/OPTIONS 请求（含写操作结果）与鉴权失败，
  只记录时间、方法、路径、操作人角色（admin/anonymous）与状态码，不记录请求头/查询串/请求体。

### Kibana 式 Dashboards 与 Dev Tools

- **Dashboards（看板）**：`/z-observer/dashboards` 页面可组合指标（PromQL 区间曲线）与日志面板
  （时间直方图 / 计数），支持自动刷新、标题编辑与多面板保存；看板通过
  `GET/POST /api/dashboards`、`GET/PUT/DELETE /api/dashboards/{id}` 服务端持久化
  （默认目录 `z.observer.dashboards.dir` / `Z_OBSERVER_DASHBOARDS_DIR`，原子写入），
  团队共享；只读角色可查看/加载，写操作需 admin 权限。
- **Dev Tools（控制台）**：`/z-observer/devtools` 页面可直接向本站 `/api/*` 发送
  GET/POST/PUT/DELETE 请求（自动携带当前连接的管理令牌），展示原始状态码、耗时与响应体，
  内置日志检索/写入/指标查询模板与历史记录；路径校验只允许本站 `/api` 相对路径，
  拒绝完整 URL/协议相对路径，避免令牌被发往外部地址。

## 告警

- 规则从 `application.yml` 声明式装配，也可 `POST /api/rules` 运行时注册。
  `GET /api/rules` 列出已装载的。
- 三类表达式：阈值 / absent / 组合布尔。
- 两段确认状态机：`OK → PENDING → FIRING → RESOLVED`。
  **本轮不再成立的实例必须显式收尾** —— 否则条件恢复时永远走不到 RESOLVED，
  「恢复通知跟随」这个验收项就发不出来。
- 两段确认有**两把闸门**，是「与」关系，缺一不可：
  - **时长闸门** `for-duration-millis`：条件要连续成立这么久；
  - **计数闸门** `for-hits`：条件要连续命中 N 个**评估周期**。
  命中-未命中交替的抖动场景，连续命中数永远攒不到 N ⇒ 永远不进 FIRING ——
  **不是把阈值调大凑出来的**，是「连续性」本身断了。
  条件断一轮 ⇒ 待确认作废 ⇒ 显式回退 `PENDING → OK`，**确认计数清零重来**。
  确认次数落在告警实例的 `hitCount` 上（`GET /api/alerts` 可读，
  `GET /api/rules` 里的 `forHits` 是这把闸门的配置值）。
- 去噪三件套：分组 group_by / 抑制 inhibit / 静默 silence。
  静默只压通知不改状态机；抑制需要成对写。
- 通知出口抽象成 `MessageChannel`，形状对齐 z-msg 渠道屏蔽层。
  **本仓不实现任何具体渠道**：钉钉/短信的凭据一律运行时从 z-mist 取，
  z-observer 里不留明文。默认挂一个写日志的渠道兜底 —— 渠道没配好时告警至少
  还留在收端日志里，不会因为「没渠道」整条消失。
- **z-msg 渠道是跨进程 HTTP 的**（`z.observer.notify.z-msg.base-url`）：
  需求 009 §1.3 的红线是 z-msg 与其它进程只能跨进程 HTTP，而 z-msg-core 又绑死
  MyBatis 数据源，把它拖成硬依赖会让收端在没有 ctc 数据源的环境里起不来。
  固定告警走 z-msg 侧的模板（需求 009 D4：固定文案走模板审核流），
  收件人按 `credentialRef` 运行时从 z-mist 取明文 —— **收端配置里没有凭据**。
- **告警文案固定带五项**：应用名 / 实例 / 规则名 / 触发值 / 时间。
  恢复通知用 `[恢复]` 前缀 + 正文「通知类型: 恢复通知（告警已消除）」与告警通知区分，
  只靠标题区分不行 —— 短信被渠道截断时两条会长得一样。
- **z-msg 不可用时：重试 → 本地落盘待发 → 后台补发，绝不静默丢。**
  待发目录 `z.observer.notify.resilient.spool-dir`（默认 `./data/notify-spool`），
  落盘文件里只有通知正文与结构化字段，**没有凭据**；
  补发次数用尽的挪进 `failed/` 留痕，不删。

### 60 秒预算拆解（M1 口径：进程挂掉 60 秒内通知到人）

| 段 | 取值 | 谁负责 |
|---|---|---|
| 抓取周期 | ≤ 5s | Prometheus 抓 `up{job=...}`（目标挂 ⇒ `up=0`） |
| 评估周期 | ≤ 15s | 收端规则评估循环（`evaluate-interval-millis`） |
| pending 确认 | 30s | `for-duration-millis`（条件要连续成立这么久才进 FIRING） |
| 渠道送达 | ~1s | z-msg 批量提交 → 渠道 provider → 收件人 |
| **合计（最坏）** | **≈ 51s** | 落在 60s 内 |

实测（真实进程演练，两轮均为 **42.8s** 到达、**14.8s** 恢复）见
`z-opc-foundation-lead/002_项目需求/003_定时任务空间/evidence/TASK-20261012-008/`。
⚠ 演练证明的是「告警真的从被杀进程走到 z-msg 渠道层并发出去了」；
最后一跳「到人（真实手机/钉钉群）」需要一条渠道凭据（z-mist 里放 + z-msg 侧渠道配置），
本组织目前没有 —— 详见那张卡的结论。

### absent 的判据

不用「查询结果为空」，用「**这条时序多久没被采到了**」。

Prometheus 的 instant 查询默认回看 5 分钟，进程刚挂时它照样返回最后一个点，
要等满 5 分钟 staleness 才判消失 —— 而 M1 的口径是 60 秒。
但也不能只看 `lastSeenMillis`：返回 -1 意味着这条时序**从来没被采到过**，
那是 job 名写错，不是进程挂了。这两种「没数据」必须分开，
否则值班的人会为一个拼错的 job 名折腾半天。

另有一个容易踩的点：**每轮都在变的值不能进 alert labels**。
labels 参与 fingerprint，每轮都变的话每轮都被当成一条新告警，
PENDING 每次从头开始，确认时长永远攒不满，通知一次都发不出去。
运行期表现是「状态停在 PENDING」，看起来像在工作。变化量进 annotations。

## D1 采集层（常驻服务 pull + push 边车）

**pull 为主 + push 边车**：pull 的目标健康本身可观测（抓不到 = 挂了，absent 天然成立）；
push 边车收口 z-schedule 批任务这类 pull 覆盖不到的短生命周期进程。

### pull 采集器

- **target 清单**：`z.observer.naming-services`（订阅 z-config naming）优先，
  `z.observer.scrape-urls`（静态兜底）次之；两个都空 = 采集层空转（打 warn，不静默）。
- **采集路径**默认 `/actuator/prometheus`（= SDK 的 `z.observer.metrics.endpoint` 默认值）。
  ⚠ **不是 `/metrics`** —— 那条路径是**收端自己**暴露自指标的地方，SDK 并不暴露它；
  按端口拼 target 时拼 `/metrics` ⇒ 采过去全是 404，而失败原因看起来像「服务挂了」。
- **exposition 解析**在 `z-observer-core` 的 `PrometheusTextParser`（text format 0.0.4）：
  读 `# HELP` / `# TYPE` / 标签 / 特殊值（`NaN` / `±Inf`）/ 可选时间戳。
  **坏行不抛异常，只记账**（`ParseResult.errors()` 带行号与原因）：一个 target 的
  exposition 里混进一行坏数据时，把整份丢掉会连带扔掉另外几十条好时序，
  全盘接受又等于把半截数据当真 —— 折中是**好数据照收、坏数据记账**。
- **解析失败按失败论**：那一轮对这个 target 的数据是不完整的，当成功入库等于用半截数据
  覆盖上一轮的好数据，而面板上看不出任何异常。

### 「抓不到」事件 = absent 数据源

抓不到必须落成**机器能读到的结构**，不能只是一行日志 —— absent 告警靠的就是
「读到这个 target 现在缺席」：

| 产物 | 位置 | 说明 |
|---|---|---|
| `ScrapeEvent` | `admin/scrape/` | 事件类型：`SCRAPE_SUCCEEDED` / `SCRAPE_FAILED` / `PARSE_FAILED` / `TARGET_VANISHED` / `TARGET_REAPPEARED` |
| `ScrapeStatus` | `admin/scrape/` | 每个 target 的当前状态（最后成功/失败时刻、连续失败次数、最后一条事件） |
| `ScrapeStatusRegistry` | `admin/scrape/` | 状态 + 事件滚动窗口（默认 500 条）；`absentTargets()` 就是缺席名单 |
| exposition | `ScrapeStatusRegistry#toExposition()` | `z_observer_scrape_target_up{target="…"}` / `z_observer_scrape_target_absent{target="…"}` / `z_observer_scrape_failures_total` / `z_observer_scrape_parse_failures_total` |

⚠ **接线状态（别当成已生效）**：采集循环（`ScrapeLoop`）已经在产出这些事件与状态，
但**它们还没有接到收端的 `/metrics`，也没有接到规则引擎** ——
那两处分别要改 `admin/config/ObserverAdminConfiguration` 与 `admin/web/SelfMetricsController`，
不在采集层卡的文件授权范围内。
⇒ 现在能读到的入口是 `ScrapeLoop#status()`（进程内 API）。
把它变成「Prometheus 抓得到 / 规则消费得到」是**下一步**，别当成本卡已完成。

### push 边车（z-schedule 批任务）

`z-observer-starter` 的 `ScheduleJobLogSidecar`：**独立进程形态**，
只读轮询 z-schedule 的 `GET /api/schedule/joblog/list`，把任务执行日志转成指标事件
（`z_observer_schedule_job_execution_total{task="…",status="success|failure"}` 等），
并在自己的端口上按 Prometheus 文本格式暴露。

- **z-schedule 侧零源码改动**：不加依赖、不改代码、不注册钩子 ——
  复用它**已经有的**任务执行日志（`JobLog`）与管理面 JSON 接口。
  改 z-schedule 的代价是每个域的调度仓都要跟着观测 SDK 走一遍。
- 边车是**常驻进程**（不是被观测的短命任务），所以它的指标由 Prometheus 抓 ——
  与「采集端拉被观测方」是同一个格式契约，方向反过来。
- 凭据（若 z-schedule 管理面要登录态）走 `Z_OBSERVER_SIDECAR_AUTH_HEADER` 环境变量，
  **值不进仓**。

### 怎么验（本地，一条命令）

```bash
# 采集层验收演练：5 个真实进程（python3.11 起 HTTP 服务，暴露 SDK writer 产出的
# text 0.0.4 exposition）→ 连续抓 → 中途杀掉一个 → 抓不到事件 → 缺席名单 → 恢复。
# 完整 10 分钟那场（类名不匹配 surefire 默认包含规则，要显式指定才跑）：
mvn -pl z-observer-admin -am test -Dtest=ScrapeAcceptanceHarness \
    -Dzobserver.scrape.acceptance.seconds=600 \
    -Dzobserver.scrape.acceptance.out=/path/to/evidence

# 常规构建里跑的是同一条通路的短跑版（十几秒）
mvn -pl z-observer-admin -am test
```

产物（`rounds.jsonl` / `samples.jsonl` / `events.txt` / `status-exposition.txt` / `summary.json`）
落在 `-Dzobserver.scrape.acceptance.out` 指定的目录。

本轮（卡 `TASK-20261012-005`）的完整演练产物与生产侧只读取证在
`z-opc-foundation-lead/002_项目需求/003_定时任务空间/evidence/TASK-20261012-005/`。

## 指标查询面（`MetricQuery`）与降级口径

M1 不带存储，直读 z-env 已有 Prometheus 本体（D2 过渡方案 B）。
查询面从第一天就抽成接口 —— **后置换自研轻 TSDB 时实现本接口即可，上层不改**
（规则引擎、控制台、REST 层一行不动）。

| 方法 | 语义 | Prometheus 端点 | 结果形态 |
|---|---|---|---|
| `instant(promql, timeMillis)` | **瞬时值** | `GET /api/v1/query` | vector |
| `range(promql, start, end, step)` | **区间向量** | `GET /api/v1/query_range` | matrix |
| `scalar(promql, timeMillis)` | **标量** | `GET /api/v1/query` | scalar |
| `lastSeenMillis(promql)` | 某时序最近一次被采集到的时间（-1 = 从来没有） | `GET /api/v1/query_range` | matrix |

支持的 PromQL 形态是**子集**。适配层**不解析 PromQL**（整串透传给 Prometheus），
所以语法上 Prometheus 收的都收；下面列的是**规则引擎实际用到**、自研 TSDB 也必须覆盖的：

- 单指标名：`z_observer_frames_total`
- 标签匹配（`=` `!=` `=~` `!~`）：`up{job="z-observer"}`、`up{job=~"z-.*"}`
- 区间向量函数：`rate(m[5m])`、`irate(m[5m])`、`increase(m[1h])`、`delta(m[1h])`
- 聚合：`sum` / `count` / `avg` / `max` / `min`，含 `sum by (job) (m)`
- 标量：`scalar(m)`、常量算术（`1+1`）
- 比较与布尔组合：`m > 0`、`m1 > 0 and m2 > 0`

**不做**（规则引擎用不上，自研 TSDB 也不必为它们写解析）：子查询（`m[5m:1m]`）、
`offset` / `@` 修饰符、recording rule 引用、`label_replace` 等改标签的函数。

### 降级：查询失败 ≠ 告警静默

| 情形 | 表现 |
|---|---|
| Prometheus 不可达 / HTTP 错误码 / 响应不合法 / PromQL 语法错 | 抛 `PrometheusQueryException`（消息带 **promql + URL + 根因**）+ 一行 WARN 日志 + 失败计数 +1 |
| 查询成功但**没有这条时序** | 返回空列表（业务事实，不是故障，不计失败） |
| 查询失败时的**规则状态** | **一个字都不动** —— 不被读成「恢复了」，也不被读成「实例挂了」 |
| 失败的可见度 | `z_observer_rule_eval_errors_total` 上涨 + `/api/alerts` 的 `evaluateErrorCount` 上涨 + 日志 |

实测（把 `Z_OBSERVER_PROMETHEUS_URL` 指向一个没人监听的端口，3 条规则 / 5 秒评估周期）：
`z_observer_rule_eval_errors_total` 30 秒内 **6 → 24**（= 3 条规则 × 12 次/分），
同时 `active_alerts` **恒为 0** —— 失败看得见，但**不冒充业务事实**。
对照组（同一份代码、Prometheus 可达）：错误计数 **0**、失败日志 **0** 行、查询正常返回。
证据：`z-opc-foundation-lead/002_项目需求/003_定时任务空间/evidence/TASK-20261012-006/`。

⚠ **谁来观测 z-observer 自己**：失败计数只在 z-observer 自己的 `/metrics` 上，
要有别的 Prometheus 来抓它（或由 z-ops 代看）。生产上 `Z_OBSERVER_PROMETHEUS_URL`
必须**显式注入** —— 不注入就落默认 `http://127.0.0.1:9090`，而集群里未必有 Prometheus 在那儿。

## 本地起

```bash
mvn clean install

# 收端（默认 8080，采集端口 14300）
# ⚠ 鉴权是 fail closed 的：本地起也要给密钥，否则进程**启动失败**并说清缺哪个环境变量。
#    生产走 Secret → 环境变量；本地临时给一个即可（值不进仓）。
export Z_OBSERVER_ADMIN_AUTH_TOKEN=local-admin-token
export Z_OBSERVER_COLLECTOR_TOKEN=local-collector-token
java -jar z-observer-admin/target/z-observer-admin.jar \
  --z.observer.prometheus-url=http://127.0.0.1:9090 \
  --z.observer.scrape-urls=http://127.0.0.1:9100/metrics

# 收端起来了？（/actuator/health 免鉴权；业务查询面要带 bearer）
curl -s http://127.0.0.1:8080/actuator/health

# 看板
cd _frontend/z-observer-component && npm install && npm run build
cd ../z-observer-suit && npm install
LOCAL_SIBLINGS=1 npm run dev     # 3020，代理 /api/ 到收端 8080
```

配置项一律无凭据字段：真值唯一居所是 `z-opc-foundation-lead/004_重要秘钥/`。

## 入站鉴权（卡 TASK-20261022-017 第 1/4 项）

收端有两道闸门，两道都 **fail closed**（缺密钥 ⇒ 启动失败，不肯「无鉴权地跑起来」）：

| 面 | 闸门 | 密钥来源 |
|---|---|---|
| 管理面 8080（NodePort 31891） | bearer 令牌，**读端点与写端点一起挡** | `Z_OBSERVER_ADMIN_AUTH_TOKEN` |
| 采集口 14300（NodePort 31430） | 共享密钥 + HMAC 握手（nonce 每次换 + 收端拒重放） | `Z_OBSERVER_COLLECTOR_TOKEN` |

- 密钥**只从环境变量 / Secret 取**，不进配置类、不进配置文件、不进仓。
- 管理面留了两条免鉴权的**存活**路：`/api/internal/health`（只答活着不活着，**不带业务数据**）
  给 k8s 探针用，以及 `/actuator/health`（组织通用口径，同样只有 `{"status":"UP"}`）——
  探针不会带 Authorization 头，而拿业务查询面当探针路径 = 在公开面上留了个业务读端点。
- SDK 侧（`z-observer-starter`）用 `z.observer.transport.auth-token` 配同一个采集口密钥；
  收端开了鉴权而 SDK 没配 ⇒ 连接被断（这是对的）。

### 采集口 TLS / mTLS

采集口可在共享密钥握手之外再加一层传输加密与双向认证（`z.observer.collector.tls.*`）：

```yaml
z.observer:
  collector:
    tls:
      enabled: true
      keystore: /etc/z-observer/tls/server.p12   # PKCS12，含服务端私钥与证书链
      keystore-type: PKCS12
      client-auth: true                          # 开启 mTLS
      truststore: /etc/z-observer/tls/clients.p12 # 信任的客户端 CA/证书
      truststore-type: PKCS12
```

| 配置 | 默认 | 说明 |
|---|---|---|
| `z.observer.collector.tls.enabled` | `false` | 开启后采集口只接受 TLS 连接（明文客户端握手中断） |
| `z.observer.collector.tls.keystore` | 空（开启时必填） | 服务端证书库路径 |
| `z.observer.collector.tls.keystore-type` | `PKCS12` | 证书库类型（PKCS12/JKS） |
| `z.observer.collector.tls.client-auth` | `false` | 开启 mTLS：客户端必须出示受信证书 |
| `z.observer.collector.tls.truststore` | 空（mTLS 必填） | 客户端证书信任库路径 |
| `z.observer.collector.tls.truststore-type` | `PKCS12` | 信任库类型 |

- 证书库口令**不进配置**：分别由环境变量 `Z_OBSERVER_COLLECTOR_KEYSTORE_PASSWORD`
  与 `Z_OBSERVER_COLLECTOR_TRUSTSTORE_PASSWORD` 注入（支持同名 JVM 系统属性）。
- TLS 处理链挂在 Netty pipeline 最前（先解密再分帧/鉴权），mTLS 校验失败在握手阶段断开。
- z-beat 输出侧配置 `outputs[].tls` 与之对接（见 z-beat README）。

### RBAC 多角色与写入配额

管理面支持多令牌、多角色（`Z_OBSERVER_ADMIN_*` 只注入密钥，角色策略在配置里）：

| 角色 | 令牌环境变量 | 默认权限 |
|---|---|---|
| `admin` | `Z_OBSERVER_ADMIN_AUTH_TOKEN`（单令牌，必填） | 全部接口 |
| `viewer` | `Z_OBSERVER_ADMIN_VIEWER_TOKENS`（逗号/换行分隔，可选） | `GET/HEAD/OPTIONS /api/**` |
| `ingest` | `Z_OBSERVER_ADMIN_INGEST_TOKENS`（逗号/换行分隔，可选） | 仅 `POST /api/logs/ingest` |

- 角色权限可用 `z.observer.admin.auth.role-rules` 覆盖/扩展（`角色 -> ["METHOD /path/**", "*"]`）。
- 缺失或未知令牌返 `401`；令牌有效但角色无权返 `403`（响应不回显令牌），
  审计日志 actor 记为对应角色名（`admin`/`viewer`/`ingest`/自定义角色）。
- HTTP 日志写入配额（`z.observer.quota.*`，0 表示不限制）：
  - `max-batch-events`（默认 `10000`）：单批超限返 `413`；
  - `max-events-per-minute`（默认 `60000`）：每分钟固定窗口超限返 `429` 并带 `Retry-After`。

## 当前阶段

M1（指标 + 告警最小闭环）已闭环。M3（traceparent 透传三处缝）已落代码：
z-util 的 `TraceIds`/`TraceContextHolder`/`GrayContext`、z-gw 的入站过滤与出站注入、
本仓的入站过滤器 + 日志补 traceId + 线程池传播。M2（日志前端收口进 z-opc）按需求卡 [007](https://github.com/z-opc-foundation/z-opc-foundation-lead/blob/main/002_项目需求/001_特性需求/007_z-observer_可观测性域/README.md)
的分阶段路线推进。

---

## 文档目录

本项目文档统一收口在 `_doc/` 下（八类固定编号表，桶按需存在）:

- [`_doc/001_arch/`](_doc/001_arch/) — 架构、接口、DB schema、协议、路线图
  - [`00-overview.md`](_doc/001_arch/00-overview.md) — 项目总览：模块架构、核心功能、对外集成与上下游、
    技术特点、目录结构
- [`_doc/003_script/`](_doc/003_script/) — 构建与发布脚本（GPG passphrase 注入器）

---

<!-- z-opc-foundation-sibling-registry:v1 -->
<!-- z-opc-foundation-sibling-registry:v1 -->
## 🔗 兄弟仓全景（z-opc-foundation 组织）

本仓隶属于 [z-opc-foundation](https://github.com/orgs/z-opc-foundation/repositories) 组织——一人公司基座的全部自研件（现存 93 仓，含私有仓；口径 2026-12-30 实读 lead 兄弟仓清单）。
> 产品成线后迁出本组织的仓（z-biz-erp / z-biz-rpa 迁入 [z-biz](https://github.com/orgs/z-biz) 组织）不在本清单内；已退役仓（z-agent-proxy / z-kb / z-ontology）迁至 [z-trash](https://github.com/z-trash) 组织 archived 只读。总清单权威持有处在 [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) `008_组织规范/005_兄弟仓清单.md`。

| 仓 | 一句话说明 |
|---|---|
| [z-agent](https://github.com/z-opc-foundation/z-agent) | 云端 Agent 平台的库与 starter——ReAct/Plan 实现 + 注册中心 + REST 网关 + 只读控制面 |
| [z-agent-kernel](https://github.com/z-opc-foundation/z-agent-kernel) | Agent 框架基座——消息/工具/记忆/provider/会话 SPI + 轻量默认实现（纯 POJO 无 Spring） |
| [z-arthas](https://github.com/z-opc-foundation/z-arthas) | 纯 z-util 生态的 Java 在线诊断工具（对标 Arthas；原名 arthas，2026-12-24 正名）——attach 运行中 JVM，watch/trace/stack/monitor/tt/jad/dump/redefine/mc/ext；1.5.0 纯反射接入 z-jvm guest VM |
| [z-asset](https://github.com/z-opc-foundation/z-asset) | 企业资产台账——实物设备全生命周期 + 域名/证书/许可到期提醒 |
| [z-beat](https://github.com/z-opc-foundation/z-beat) | 轻量服务端日志采集代理（Z-BEAT）——按 z-observer 帧协议采集上报，配 z-observer / z-olap 消费 |
| [z-biz](https://github.com/z-opc-foundation/z-biz) | 商务外壳域——客户/合同/票据/对账四聚合 |
| [z-boot](https://github.com/z-opc-foundation/z-boot) | Spring Boot Starter 聚合仓 + 版本权威（火车制）——唯一消费入口 z-boot-parent |
| [z-bot](https://github.com/z-opc-foundation/z-bot) | 本地 agent 应用——终端 CLI + HTTP/SSE web 控制台 + 多通道 gateway（飞书/钉钉/webhook） |
| [z-cache](https://github.com/z-opc-foundation/z-cache) | RESP2 协议兼容的分布式内存缓存——Java 8 + Netty，Redis 客户端零修改直连 |
| [z-camuda](https://github.com/z-opc-foundation/z-camuda) | 【已退役·归档】基于 Camunda 的工作流封装层（原 z-wf 改名，与现行 z-wf 无共同历史） |
| [z-chaos](https://github.com/z-opc-foundation/z-chaos) | 纯 z-util 生态的 Java 混沌工程/故障注入工具（对标 ChaosBlade 的 JVM 方法级注入面）——attach 运行中 JVM，不改代码不重启，对指定类/方法注入延迟/异常/返回空值/比例抽样故障，destroy/reset 秒级回滚字节码 |
| [z-cognition](https://github.com/z-opc-foundation/z-cognition) | 业务认知域/认知舱——术语/概念/证据链 + memory/kb/ontology 渐进式模块 |
| [z-community](https://github.com/z-opc-foundation/z-community) | 社区线——技术社区/学习专栏/市场资源（自 z-team-org-community 独立成仓） |
| [z-config](https://github.com/z-opc-foundation/z-config) | 分布式配置中心 + 服务注册中心（类 Nacos）——Netty 长连接推送 + React 控制台 |
| [z-coord](https://github.com/z-opc-foundation/z-coord) | 分布式协调基础层（Raft 共识 + MVCC KV + Lease + Watch + Txn + 选主/锁/服务注册 recipe）——对标 etcd/ZooKeeper 内核，z-opcs/z-rpc 已依赖 |
| [z-crm](https://github.com/z-opc-foundation/z-crm) | 客户关系管理（CRM）——客户/联系人/商机/跟进/线索/合同/回款/任务/工单 9 表 + 总览统计，一个依赖拿到全套 `/api/crm/**` 与 `/z-crm/*` 前端面 |
| [z-ctc](https://github.com/z-opc-foundation/z-ctc) | 4A 中心——认证/授权/账户/审计，多租户 JWT + SSO 跨子域 |
| [z-db](https://github.com/z-opc-foundation/z-db) | 自研 Java 17 嵌入式关系型数据库——SQL/索引/事务/WAL+快照持久化 + JDBC 驱动 |
| [z-depot](https://github.com/z-opc-foundation/z-depot) | 自研制品仓库——Maven/npm/OCI 镜像与通用制品托管，替代外部 Nexus（2026-12-30 建仓并推送骨架） |
| [z-dms](https://github.com/z-opc-foundation/z-dms) | 数据源管控底座——统一登记、统一建池、统一探活、变更统一推送 |
| [z-docdb](https://github.com/z-opc-foundation/z-docdb) | 轻量嵌入式文档数据库（JSON 文档 + 过滤器 + 更新算子 + 二级索引 + 聚合）——存储引擎复用 z-util-kv，零第三方运行时依赖 |
| [z-env](https://github.com/z-opc-foundation/z-env) | 本地中间件与基础设施环境——31 个 docker-compose 场景 + make 一键运维 |
| [z-erp](https://github.com/z-opc-foundation/z-erp) | 进销存（ERP）全栈独立仓——物料/供应商/仓库/库存/采购/销售/退货/调拨/盘点 17 表 + 总览，出入库校验库存走事务回滚（⚠ 2026-11-18 旧 z-erp 迁入 z-biz 更名 z-biz-erp；本仓为 2026-12-19 同名重建新仓，与旧仓无共同历史） |
| [z-etl](https://github.com/z-opc-foundation/z-etl) | ETL 引擎——DataX 式线性作业 + Flink 式 DAG 流管道（键控状态/水位/窗口） |
| [z-ext](https://github.com/z-opc-foundation/z-ext) | Java 扩展点框架——@ExtPoint/@ExtImpl 运行期选实现，五档侵入方式 |
| [z-fms](https://github.com/z-opc-foundation/z-fms) | 新制造财务管理系统（FMS）——总账/凭证/科目/账簿/结账/应收应付/往来/资金/费用/成本/固定资产/工资/预算/发票税务/报表/分析/驾驶舱 16 域 + z-meta 元数据仓，`/api/fms/**` 与 `/z-fms/*` |
| [z-frontend-chart](https://github.com/z-opc-foundation/z-frontend-chart) | 平台共享图表包 @yuku123/z-frontend-chart——自研零依赖 Canvas 2D 引擎（16 类图型）+ ECharts 适配层 + ChartOption 契约（2026-12-19 自 z-frontend-render 隔离；0.3.0 图型大扩展） |
| [z-frontend-common](https://github.com/z-opc-foundation/z-frontend-common) | 全仓共享前端基座——AppLayout/LoginPage 等前端规范的唯一承载 |
| [z-frontend-markdown](https://github.com/z-opc-foundation/z-frontend-markdown) | Markdown 通用共享组件包（npm）——MarkdownLiveEditor/NoteMarkdown/MermaidBlock 单一真源 |
| [z-frontend-render](https://github.com/z-opc-foundation/z-frontend-render) | 平台共享前端渲染引擎——后端 schema 是唯一事实源，报表与低代码共用 |
| [z-graph](https://github.com/z-opc-foundation/z-graph) | 独立图数据库——MVCC 版本链存储 + OpenCypher 子集 + Bolt 风格协议 + React 控制台 |
| [z-gw](https://github.com/z-opc-foundation/z-gw) | 自研高性能 API 网关——Netty 手写运行时，Route/Predicate/Filter 模型可嵌 Spring Boot |
| [z-indexer](https://github.com/z-opc-foundation/z-indexer) | 【已抛弃·不克隆】代码索引服务——仓库注册表 + 定时重建索引 + 符号/调用链查询（CEO 2026-12-16 口径已抛弃，能力归 z-cognition 承接） |
| [z-introduce](https://github.com/z-opc-foundation/z-introduce) | 组织仓库展示站——全仓实测元数据汇总成可搜索静态站点 |
| [z-jvm](https://github.com/z-opc-foundation/z-jvm) | 用 Java 写的迷你 JVM——自研类加载 + 字节码解释器 + 宿主互操作；1.1.0 带 guest 诊断桥（可被 z-arthas attach 观测与热替换） |
| [z-kv](https://github.com/z-opc-foundation/z-kv) | 自研 Java 17 嵌入式有序 KV 引擎——LSM-Tree/WAL/SSTable/Bloom 过滤/快照/写批/分级压缩，零第三方运行时依赖（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-laya](https://github.com/z-opc-foundation/z-laya) | 本地决策模型服务与语料/训练管理台——Jev 兼容的结构化判定（choice/score/noul 带概率），自养语料与模型（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-lc](https://github.com/z-opc-foundation/z-lc) | 低代码平台——DB 驱动通用 CRUD 引擎 + 报表/模型设计框架 |
| [z-llm-agent](https://github.com/z-opc-foundation/z-llm-agent) | CLI Agent 服务化——把本机 CLI agent（CC/Hermes/Qoder 等）暴露成 OpenAI 兼容对话 API |
| [z-llm-gateway](https://github.com/z-opc-foundation/z-llm-gateway) | LLM 网关——OpenAI/Anthropic 双协议面 + 多 vendor 凭据池、限流与 token 记账 |
| [z-llm-msghub](https://github.com/z-opc-foundation/z-llm-msghub) | msgHub 中心消息路由——WebSocket 中心枢纽 + Agent 侧客户端 SDK |
| [z-mcp](https://github.com/z-opc-foundation/z-mcp) | MCP 服务端 + 上游聚合网关——Java 8 手写协议层，Spring Boot 自动装配 |
| [z-meta](https://github.com/z-opc-foundation/z-meta) | 元数据管理平台——租户/应用/接口清单登记 + @BizModel 业务模型采集 |
| [z-mill](https://github.com/z-opc-foundation/z-mill) | 资料磨坊——全格式文档转 Markdown/JSON/纯文本/HTML（对标 MinerU） |
| [z-mist](https://github.com/z-opc-foundation/z-mist) | KMS 分布式密钥/秘密管理平台——集中加密存储 + Netty 协议 + starter 嵌入 |
| [z-mq](https://github.com/z-opc-foundation/z-mq) | 自研分布式消息队列——NameServer+Broker+Store，形状对标 RocketMQ、自有 Netty 协议 |
| [z-msg](https://github.com/z-opc-foundation/z-msg) | 多通道消息 + WebSocket 实时下发基础设施——短信/邮件/站内信/Webhook/IM 平台 |
| [z-observer](https://github.com/z-opc-foundation/z-observer) | 可观测性域——指标/日志/链路 + 告警引擎 **（本仓）** |
| [z-olap](https://github.com/z-opc-foundation/z-olap) | 自研 Java 17 嵌入式列式分析与日志数仓——时间分区/WAL/列式压缩段 + SQL 分析查询 + 保留与压缩 |
| [z-opc](https://github.com/z-opc-foundation/z-opc) | 一人公司统一后端+统一前端——单 JVM all-in-one 承载协作/Agent/RPA/交易/资产等业务域与自研中间件 |
| [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) | 组织治理大脑——事实表、强制规范、跨仓工具集、新机器恢复钥匙（本清单权威持有处） |
| [z-opcs](https://github.com/z-opc-foundation/z-opcs) | 任务撮合/服务市场——用户付费发布诉求，持有者接单完成，金额自动瓜分 |
| [z-ops](https://github.com/z-opc-foundation/z-ops) | 个人公司运维平台——部署单元/镜像构建/WebShell/K8s 巡检 + Ops Agent 执行器 |
| [z-oss](https://github.com/z-opc-foundation/z-oss) | 对象存储服务——自持 local 后端 + aliyun/s3 对接层，starter 注入 OssTemplate |
| [z-product](https://github.com/z-opc-foundation/z-product) | 产品设计信息汇总仓（开发域 PM 工件） |
| [z-qa](https://github.com/z-opc-foundation/z-qa) | 步骤式 API 链路测试平台——用例/计划/执行/报告/质量看板（对标 TestRail·MeterSphere） |
| [z-rpc](https://github.com/z-opc-foundation/z-rpc) | Java 8 + Netty RPC 框架——微内核 + SPI 插件化，形状参照 Dubbo/gRPC |
| [z-rtc](https://github.com/z-opc-foundation/z-rtc) | 生产级实时音视频基础层（WebRTC 信令 + SDP/ICE 协商 + SFU 房间转发 + 媒体轨道模型）——对标 LiveKit/Janus 传输面，JDK 17 + Netty，与 z-voice-demo（ASR/TTS 对话）分工不重叠 |
| [z-schedule](https://github.com/z-opc-foundation/z-schedule) | 分布式任务调度中枢（对标 XXL-Job）——选主 + 时间环排期，starter 嵌入宿主 |
| [z-script](https://github.com/z-opc-foundation/z-script) | 多 DSL 脚本平台 + Mock 平台——沙箱执行/版本灰度/可注册 MCP Tool，starter 内嵌 |
| [z-search](https://github.com/z-opc-foundation/z-search) | 自研 Java 17 全文检索与分析引擎——ES 风格 REST API + 控制台 |
| [z-security](https://github.com/z-opc-foundation/z-security) | 安全线缝合层（原名 z-biz-security，2026-12-15 正名）——场景化策略注册 + 四段流水线缝合与拦截判定 |
| [z-security-audit](https://github.com/z-opc-foundation/z-security-audit) | 审计与合规留痕（数据安全线留痕段）——事件模型 + 哈希链 + 事件出口 SPI + 留存期策略（原 z-audit，2026-12-21 核实 org 内已更名） |
| [z-security-baseline](https://github.com/z-opc-foundation/z-security-baseline) | 终端基线合规引擎（终端安全线预防面）——规则库 + 只读探针 + 判定 + 评分 + 报告 + CLI |
| [z-security-cloud](https://github.com/z-opc-foundation/z-security-cloud) | 云安全态势与权限治理工作台（安全线云原生面）——CSPM 配置检查 + CIEM 权限治理 + 暴露路径 |
| [z-security-compliance](https://github.com/z-opc-foundation/z-security-compliance) | 安全合规与治理工作台（安全线编排系统）——等保2.0/ISO27001 控制项 → 跨仓证据 → 四态评估 + 差距分析 |
| [z-security-detect](https://github.com/z-opc-foundation/z-security-detect) | 端点检测引擎（终端安全线判别面）——规则库 + 条件求值 + 窗口阈值 + 告警抑制 |
| [z-security-forensics](https://github.com/z-opc-foundation/z-security-forensics) | 终端取证引擎（终端安全线复盘面）——证据链 + 时间线 + 可核验取证包 |
| [z-security-llm](https://github.com/z-opc-foundation/z-security-llm) | LLM 应用安全守卫与评测工作台（安全线 AI 攻击面）——四点位护栏 + 工具分级策略 + 红队评测 |
| [z-security-mask](https://github.com/z-opc-foundation/z-security-mask) | 脱敏与遮蔽引擎（数据安全线脱敏段）——按敏感命中位置遮蔽，策略即数据（原 z-mask，2026-12-21 核实已更名） |
| [z-security-network](https://github.com/z-opc-foundation/z-security-network) | 网络安全策略审计台（安全线网络面）——规则表审计 + 遮蔽/冗余 + 推断暴露面 + 分段合规 |
| [z-security-redteam](https://github.com/z-opc-foundation/z-security-redteam) | 紫队与检测覆盖度工作台（安全线红队侧）——威胁画像 + 假设 + 覆盖度 + 检测工程待办 |
| [z-security-response](https://github.com/z-opc-foundation/z-security-response) | 响应处置引擎（终端安全线动手面）——剧本 + 审批闸 + 执行器 + 回滚 |
| [z-security-secret](https://github.com/z-opc-foundation/z-security-secret) | 凭据泄露检测台（安全线 secret 扫描面）——规则 + 掩码指纹 + 白名单 + 准入闸（不存原文不验活） |
| [z-security-sense](https://github.com/z-opc-foundation/z-security-sense) | 敏感识别与分类分级引擎（数据安全线底座）——规则目录 + 可插拔识别器 + 分类分级（原 z-sense，2026-12-21 核实已更名） |
| [z-security-supplychain](https://github.com/z-opc-foundation/z-security-supplychain) | 软件供应链安全与准入工作台（安全线供应链面）——SBOM + 依赖漏洞 + 许可证 + 制品验签 + 准入闸 |
| [z-security-telemetry](https://github.com/z-opc-foundation/z-security-telemetry) | 终端采集与遥测引擎（终端安全线事实来源）——事件模型 + 5 类探测器 + 编排 + 去重 + NDJSON 导出 |
| [z-security-threatintel](https://github.com/z-opc-foundation/z-security-threatintel) | 威胁情报与狩猎工作台（终端安全线情报面）——IOC 库 + 导入校验 + 指标比对 + 狩猎 |
| [z-security-threatmodel](https://github.com/z-opc-foundation/z-security-threatmodel) | 威胁建模与风险评估工作台（安全线设计期）——DFD + STRIDE + 攻击树 + DREAD + 覆盖矩阵 |
| [z-security-vuln](https://github.com/z-opc-foundation/z-security-vuln) | 脆弱性管理工作台（安全线处置闭环）——漏洞/资产目录 + 状态机 + SLA + 例外到期 + 逾期复测 |
| [z-security-watermark](https://github.com/z-opc-foundation/z-security-watermark) | 水印引擎（数据安全线水印段）——显式文字/图片隐写/盲水印，三种技术成对「打+验」（原 z-watermark，2026-12-21 核实已更名） |
| [z-skill](https://github.com/z-opc-foundation/z-skill) | Skill 平台聚合器——归一化各家 Skill 形状，再按各家 API 形状发回 |
| [z-surl](https://github.com/z-opc-foundation/z-surl) | 短网址服务——短码生成/解析/命中统计，starter 一行集成 |
| [z-task](https://github.com/z-opc-foundation/z-task) | 任务协作平台——项目空间/看板/任务卡片（看板范式，对标 Trello·Teambition） |
| [z-team](https://github.com/z-opc-foundation/z-team) | 数字员工协同域——全栈独立仓，自 z-opc 毕业 |
| [z-trade](https://github.com/z-opc-foundation/z-trade) | 交易域独立仓——自 z-opc reactor 迁出 |
| [z-training](https://github.com/z-opc-foundation/z-training) | 培训线——课程/路径/考试/素材/视频/积分（自 z-team-org-learning 独立成仓并更名 training） |
| [z-tsdb](https://github.com/z-opc-foundation/z-tsdb) | 自研 Java 17 嵌入式时序数据库——标签索引/时间分区/WAL/列式压缩段 + 降采样聚合 |
| [z-util](https://github.com/z-opc-foundation/z-util) | 底层 Java 工具库——89 个模块 POM，Java 8/17 口径，按需引用按需升级 |
| [z-vector](https://github.com/z-opc-foundation/z-vector) | 自研 Java 向量数据库——嵌入式+可独立部署，ANN+Payload 过滤，兼容 Qdrant REST |
| [z-voice-demo](https://github.com/z-opc-foundation/z-voice-demo) | 语音链路 demo——流式识别→kernel LLM→流式 TTS→可打断 的契约验证实现 |
| [z-webide](https://github.com/z-opc-foundation/z-webide) | 企业级 WebIDE 后端——Git 仓/共享目录秒变 code-server 实例，全生命周期管理 |
| [z-wf](https://github.com/z-opc-foundation/z-wf) | 自研流程引擎——不依赖 Camunda/Flowable，定义层与运行时全自研 |
