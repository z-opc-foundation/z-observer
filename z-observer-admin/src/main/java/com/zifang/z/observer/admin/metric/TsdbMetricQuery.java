package com.zifang.z.observer.admin.metric;

import com.zifang.z.tsdb.RawPoint;
import com.zifang.z.tsdb.TsQuery;
import com.zifang.z.tsdb.TsResult;
import com.zifang.z.tsdb.Tsdb;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 基于 z-tsdb 的 {@link MetricQuery} 实现。
 *
 * <p>覆盖规则引擎与查询面用到的 PromQL 子集：单指标名 + 标签匹配（= != =~ !~）、
 * 区间向量函数（rate/irate/increase/delta）、聚合（sum/avg/min/max/count，支持 by）、
 * scalar、常量算术与比较/and 布尔组合。
 *
 * <p>即时查询通过 {@link Tsdb#queryRaw} 取最新点；区间查询对「纯选择器」和
 * 「聚合(选择器)」走 {@link Tsdb#query(TsQuery)} 做分桶降采样/聚合，
 * 其余表达式按 step 逐步在 tsdb 上求值。解析错误或 tsdb 失败一律抛
 * {@link PrometheusQueryException}，不伪装成空结果。
 */
public final class TsdbMetricQuery implements MetricQuery {

    /** 即时查询默认回看窗口（与 Prometheus 默认 staleness 口径一致）。 */
    private static final long DEFAULT_LOOKBACK_MILLIS = 5 * 60 * 1000L;
    /** 单次区间查询允许的最大步数，防止畸形参数把服务打爆。 */
    private static final int MAX_RANGE_STEPS = 100_000;

    private final TsdbMetricStore store;

    /** 查询失败计数（不含「查不到这条时序」）。 */
    private volatile long failureCount;
    private volatile long lastFailureMillis = -1L;
    private volatile String lastFailureMessage;

    public TsdbMetricQuery(TsdbMetricStore store) {
        if (store == null) {
            throw new IllegalArgumentException("TsdbMetricStore 必填");
        }
        this.store = store;
    }

    public TsdbMetricStore store() {
        return store;
    }

    @Override
    public List<Series> instant(String promql, long timeMillis) {
        try {
            Expr expr = parse(promql);
            List<Series> out = expr.evalInstant(this, timeMillis);
            sortSeries(out);
            return out;
        } catch (PrometheusQueryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failure(promql, e);
        }
    }

    @Override
    public List<Series> range(String promql, long startMillis, long endMillis, long stepMillis) {
        if (startMillis <= 0 || endMillis <= 0 || endMillis < startMillis) {
            throw new IllegalArgumentException("区间非法: " + startMillis + ".." + endMillis);
        }
        if (stepMillis <= 0) {
            throw new IllegalArgumentException("step 必须为正: " + stepMillis);
        }
        long steps = (endMillis - startMillis) / stepMillis + 1;
        if (steps > MAX_RANGE_STEPS) {
            throw new PrometheusQueryException("区间查询步数过多: " + steps
                    + " [promql=" + promql + "]");
        }
        try {
            Expr expr = parse(promql);
            List<Series> out;
            if (expr instanceof SelectorExpr) {
                out = rangeSelector((SelectorExpr) expr, startMillis, endMillis, stepMillis);
            } else if (expr instanceof AggExpr && ((AggExpr) expr).inner instanceof SelectorExpr) {
                out = rangeAgg((AggExpr) expr, (SelectorExpr) ((AggExpr) expr).inner,
                        startMillis, endMillis, stepMillis);
            } else {
                out = new ArrayList<Series>();
                for (long t = startMillis; t <= endMillis; ) {
                    List<Series> at = expr.evalInstant(this, t);
                    for (Series s : at) {
                        out.add(new Series(s.labels(), s.value(), t));
                    }
                    if (endMillis - t < stepMillis) {
                        break;
                    }
                    t += stepMillis;
                }
            }
            sortSeries(out);
            return out;
        } catch (PrometheusQueryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failure(promql, e);
        }
    }

    @Override
    public double scalar(String promql, long timeMillis) {
        try {
            Expr expr = parse(promql);
            return expr.evalScalar(this, timeMillis);
        } catch (PrometheusQueryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failure(promql, e);
        }
    }

    @Override
    public long lastSeenMillis(String promql) {
        try {
            Expr expr = parse(promql);
            SelectorExpr selector = firstSelector(expr);
            if (selector == null) {
                return -1L;
            }
            List<RawPoint> points = selector.queryRaw(this, Long.MIN_VALUE, Long.MAX_VALUE);
            long newest = -1L;
            for (RawPoint p : points) {
                if (p.timestamp() > newest) {
                    newest = p.timestamp();
                }
            }
            return newest;
        } catch (PrometheusQueryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failure(promql, e);
        }
    }

    /** 查询失败累计次数（不含「查不到这条时序」）。 */
    public long failureCount() {
        return failureCount;
    }

    public long lastFailureMillis() {
        return lastFailureMillis;
    }

    public String lastFailureMessage() {
        return lastFailureMessage;
    }

    private PrometheusQueryException failure(String promql, Throwable cause) {
        failureCount++;
        lastFailureMillis = System.currentTimeMillis();
        String detail = cause.getMessage() == null
                ? cause.getClass().getSimpleName() : cause.getMessage();
        lastFailureMessage = detail;
        return new PrometheusQueryException("TSDB 查询失败: " + detail
                + " [promql=" + promql + "]", cause);
    }

    // ==================== 查询辅助（供 AST 调用） ====================

    Tsdb tsdb() {
        return store.tsdb();
    }

    List<RawPoint> queryRaw(String measurement, long from, long to,
                            Map<String, String> eqFilters) {
        return tsdb().queryRaw(measurement, from, to, eqFilters);
    }

    /** 区间查询：纯选择器走 Tsdb 聚合（按 step 分桶取 LAST）实现降采样。 */
    private List<Series> rangeSelector(SelectorExpr selector, long start, long end, long step) {
        if (!selector.canPushToTsdb()) {
            List<Series> out = new ArrayList<Series>();
            for (long t = start; t <= end; ) {
                List<Series> at = selector.evalInstant(this, t);
                for (Series s : at) {
                    out.add(new Series(s.labels(), s.value(), t));
                }
                if (end - t < step) break;
                t += step;
            }
            return out;
        }
        Set<String> keys = tsdb().tagKeys(selector.measurement);
        List<String> groupBy = new ArrayList<String>(keys);
        TsQuery query = TsQuery.builder(selector.measurement)
                .field(TsdbMetricStore.VALUE_FIELD)
                .range(start, end + 1)
                .tags(selector.equalityFilters())
                .interval(step)
                .agg(TsQuery.Agg.LAST);
        if (!groupBy.isEmpty()) {
            query.groupBy(groupBy.toArray(new String[0]));
        }
        TsResult result = tsdb().query(query);
        List<Series> out = new ArrayList<Series>();
        for (TsResult.Series s : result.series()) {
            Map<String, String> labels = cleanGroupTags(s.tags(), true);
            for (TsResult.Bucket b : s.buckets()) {
                out.add(new Series(labels, b.value(), b.timestamp()));
            }
        }
        return out;
    }

    /** 聚合(选择器) 区间查询：直接走 Tsdb.query 的分桶聚合。 */
    private List<Series> rangeAgg(AggExpr agg, SelectorExpr selector,
                                  long start, long end, long step) {
        if (!selector.canPushToTsdb() || selector.rangeMillis > 0) {
            List<Series> out = new ArrayList<Series>();
            for (long t = start; t <= end; ) {
                List<Series> at = agg.evalInstant(this, t);
                for (Series s : at) {
                    out.add(new Series(s.labels(), s.value(), t));
                }
                if (end - t < step) break;
                t += step;
            }
            return out;
        }
        TsQuery.Agg tsAgg = toTsAgg(agg.name);
        TsQuery query = TsQuery.builder(selector.measurement)
                .field(TsdbMetricStore.VALUE_FIELD)
                .range(start, end + 1)
                .tags(selector.equalityFilters())
                .interval(step)
                .agg(tsAgg);
        if (!agg.by.isEmpty()) {
            query.groupBy(agg.by.toArray(new String[0]));
        }
        TsResult result = tsdb().query(query);
        List<Series> out = new ArrayList<Series>();
        for (TsResult.Series s : result.series()) {
            Map<String, String> labels = cleanGroupTags(s.tags(), false);
            for (TsResult.Bucket b : s.buckets()) {
                out.add(new Series(labels, b.value(), b.timestamp()));
            }
        }
        return out;
    }

    private static TsQuery.Agg toTsAgg(String agg) {
        if ("sum".equals(agg)) return TsQuery.Agg.SUM;
        if ("avg".equals(agg)) return TsQuery.Agg.AVG;
        if ("min".equals(agg)) return TsQuery.Agg.MIN;
        if ("max".equals(agg)) return TsQuery.Agg.MAX;
        if ("count".equals(agg)) return TsQuery.Agg.COUNT;
        throw new QueryParseException("不支持的聚合: " + agg);
    }

    private static Map<String, String> cleanGroupTags(Map<String, String> tags, boolean dropEmpty) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (tags == null) {
            return out;
        }
        for (Map.Entry<String, String> e : tags.entrySet()) {
            if (dropEmpty && (e.getValue() == null || e.getValue().isEmpty())) {
                continue;
            }
            out.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    private static void sortSeries(List<Series> list) {
        Collections.sort(list, (a, b) -> {
            int c = a.seriesKey().compareTo(b.seriesKey());
            if (c != 0) return c;
            return Long.compare(a.timestampMillis(), b.timestampMillis());
        });
    }

    private static SelectorExpr firstSelector(Expr expr) {
        if (expr instanceof SelectorExpr) {
            return (SelectorExpr) expr;
        }
        if (expr instanceof AggExpr) {
            return firstSelector(((AggExpr) expr).inner);
        }
        if (expr instanceof FuncExpr) {
            return firstSelector(((FuncExpr) expr).inner);
        }
        if (expr instanceof UnaryExpr) {
            return firstSelector(((UnaryExpr) expr).inner);
        }
        if (expr instanceof BinaryExpr) {
            SelectorExpr l = firstSelector(((BinaryExpr) expr).left);
            return l != null ? l : firstSelector(((BinaryExpr) expr).right);
        }
        return null;
    }

    // ==================== 表达式 AST ====================

    private interface Expr {
        List<Series> evalInstant(TsdbMetricQuery q, long time);

        default double evalScalar(TsdbMetricQuery q, long time) {
            if (this instanceof NumberExpr) {
                return ((NumberExpr) this).value;
            }
            List<Series> v = evalInstant(q, time);
            if (v.isEmpty()) {
                return Double.NaN;
            }
            if (v.size() > 1) {
                throw new QueryParseException("标量表达式返回了 " + v.size() + " 条时序");
            }
            return v.get(0).value();
        }
    }

    private static final class NumberExpr implements Expr {
        final double value;

        NumberExpr(double value) {
            this.value = value;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            return Collections.singletonList(new Series(
                    Collections.<String, String>emptyMap(), value, time));
        }
    }

    private static final class LabelMatcher {
        final String name;
        final String op;
        final String value;
        final Pattern pattern;

        LabelMatcher(String name, String op, String value) {
            this.name = name;
            this.op = op;
            this.value = value;
            if ("=~".equals(op) || "!~".equals(op)) {
                try {
                    this.pattern = Pattern.compile("^(?:" + value + ")$");
                } catch (PatternSyntaxException e) {
                    throw new QueryParseException("标签正则非法: " + value);
                }
            } else {
                this.pattern = null;
            }
        }

        boolean matches(Map<String, String> tags) {
            String actual = tags.get(name);
            if (actual == null) {
                actual = "";
            }
            switch (op) {
                case "=":
                    return actual.equals(value);
                case "!=":
                    return !actual.equals(value);
                case "=~":
                    return pattern.matcher(actual).matches();
                case "!~":
                    return !pattern.matcher(actual).matches();
                default:
                    throw new QueryParseException("未知标签匹配符: " + op);
            }
        }
    }

    private static final class SelectorExpr implements Expr {
        final String measurement;
        final List<LabelMatcher> matchers;
        long rangeMillis;

        SelectorExpr(String measurement, List<LabelMatcher> matchers) {
            this.measurement = measurement;
            this.matchers = matchers;
        }

        boolean canPushToTsdb() {
            if (rangeMillis > 0) {
                return false;
            }
            for (LabelMatcher m : matchers) {
                if (!"=".equals(m.op)) {
                    return false;
                }
            }
            return true;
        }

        Map<String, String> equalityFilters() {
            Map<String, String> filters = new LinkedHashMap<String, String>();
            for (LabelMatcher m : matchers) {
                if ("=".equals(m.op)) {
                    filters.put(m.name, m.value);
                }
            }
            return filters;
        }

        List<RawPoint> queryRaw(TsdbMetricQuery q, long from, long to) {
            List<RawPoint> raw = q.queryRaw(measurement, from, to, equalityFilters());
            if (matchers.isEmpty()) {
                return raw;
            }
            List<RawPoint> out = new ArrayList<RawPoint>(raw.size());
            for (RawPoint p : raw) {
                if (matches(p)) {
                    out.add(p);
                }
            }
            return out;
        }

        private boolean matches(RawPoint p) {
            for (LabelMatcher m : matchers) {
                if (!m.matches(p.tags())) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            long from = time == Long.MIN_VALUE ? Long.MIN_VALUE : time - DEFAULT_LOOKBACK_MILLIS;
            long to = time == Long.MAX_VALUE ? Long.MAX_VALUE : time + 1;
            List<RawPoint> points = queryRaw(q, from, to);
            Map<String, RawPoint> latest = new LinkedHashMap<String, RawPoint>();
            for (RawPoint p : points) {
                if (p.timestamp() > time) {
                    continue;
                }
                Object field = p.field(TsdbMetricStore.VALUE_FIELD);
                if (!(field instanceof Number)) {
                    continue;
                }
                String key = labelKey(p.tags());
                RawPoint existing = latest.get(key);
                if (existing == null || p.timestamp() >= existing.timestamp()) {
                    latest.put(key, p);
                }
            }
            List<Series> out = new ArrayList<Series>();
            for (RawPoint p : latest.values()) {
                double value = ((Number) p.field(TsdbMetricStore.VALUE_FIELD)).doubleValue();
                out.add(new Series(p.tags(), value, p.timestamp()));
            }
            return out;
        }
    }

    private static final class UnaryExpr implements Expr {
        final String op;
        final Expr inner;

        UnaryExpr(String op, Expr inner) {
            this.op = op;
            this.inner = inner;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            List<Series> in = inner.evalInstant(q, time);
            if (!"-".equals(op)) {
                return in;
            }
            List<Series> out = new ArrayList<Series>(in.size());
            for (Series s : in) {
                out.add(new Series(s.labels(), -s.value(), s.timestampMillis()));
            }
            return out;
        }
    }

    private static final class FuncExpr implements Expr {
        final String name;
        final Expr inner;

        FuncExpr(String name, Expr inner) {
            this.name = name;
            this.inner = inner;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            if ("scalar".equals(name)) {
                double value = inner.evalScalar(q, time);
                if (Double.isNaN(value)) {
                    return Collections.emptyList();
                }
                return Collections.singletonList(new Series(
                        Collections.<String, String>emptyMap(), value, time));
            }
            if (!(inner instanceof SelectorExpr)) {
                throw new QueryParseException(name + "() 只支持区间向量选择器");
            }
            SelectorExpr sel = (SelectorExpr) inner;
            long range = sel.rangeMillis;
            if (range <= 0) {
                throw new QueryParseException(name + "() 缺少区间，例如 " + sel.measurement + "[5m]");
            }
            long from = time - range + 1;
            if (from > time) {
                from = time;
            }
            List<RawPoint> points = sel.queryRaw(q, from, time + 1);
            Map<String, List<RawPoint>> bySeries = new LinkedHashMap<String, List<RawPoint>>();
            for (RawPoint p : points) {
                if (p.timestamp() <= time - range || p.timestamp() > time) {
                    continue;
                }
                if (!(p.field(TsdbMetricStore.VALUE_FIELD) instanceof Number)) {
                    continue;
                }
                bySeries.computeIfAbsent(labelKey(p.tags()), k -> new ArrayList<RawPoint>()).add(p);
            }
            List<Series> out = new ArrayList<Series>();
            for (List<RawPoint> seriesPoints : bySeries.values()) {
                seriesPoints.sort((a, b) -> Long.compare(a.timestamp(), b.timestamp()));
                Double value = computeRangeFunction(name, seriesPoints, range);
                if (value != null) {
                    out.add(new Series(seriesPoints.get(0).tags(), value.doubleValue(), time));
                }
            }
            return out;
        }

        private static Double computeRangeFunction(String name, List<RawPoint> pts, long range) {
            if (pts.size() < 2) {
                return null;
            }
            if ("delta".equals(name)) {
                double first = num(pts.get(0));
                double last = num(pts.get(pts.size() - 1));
                return Double.valueOf(last - first);
            }
            if ("irate".equals(name)) {
                RawPoint prev = pts.get(pts.size() - 2);
                RawPoint last = pts.get(pts.size() - 1);
                long dt = last.timestamp() - prev.timestamp();
                if (dt <= 0) {
                    return null;
                }
                double delta = num(last) - num(prev);
                if (delta < 0) {
                    delta = num(last);
                }
                return Double.valueOf(delta / (dt / 1000.0d));
            }
            double increase = 0;
            double prev = num(pts.get(0));
            for (int i = 1; i < pts.size(); i++) {
                double cur = num(pts.get(i));
                if (cur < prev) {
                    increase += cur;
                } else {
                    increase += cur - prev;
                }
                prev = cur;
            }
            long span = pts.get(pts.size() - 1).timestamp() - pts.get(0).timestamp();
            if ("increase".equals(name)) {
                return Double.valueOf(increase);
            }
            if (span <= 0) {
                return null;
            }
            return Double.valueOf(increase / (span / 1000.0d));
        }

        private static double num(RawPoint p) {
            return ((Number) p.field(TsdbMetricStore.VALUE_FIELD)).doubleValue();
        }
    }

    private static final class AggExpr implements Expr {
        final String name;
        final List<String> by;
        final Expr inner;

        AggExpr(String name, List<String> by, Expr inner) {
            this.name = name;
            this.by = by;
            this.inner = inner;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            List<Series> input = inner.evalInstant(q, time);
            Map<String, List<Series>> groups = new LinkedHashMap<String, List<Series>>();
            Map<String, Map<String, String>> groupLabels = new LinkedHashMap<String, Map<String, String>>();
            for (Series s : input) {
                Map<String, String> labels = new LinkedHashMap<String, String>();
                StringBuilder key = new StringBuilder();
                for (String k : by) {
                    String v = s.labels().get(k);
                    if (v != null) {
                        labels.put(k, v);
                    }
                    key.append(k).append('\u0001').append(v == null ? "" : v).append('\u0002');
                }
                String gk = key.toString();
                groups.computeIfAbsent(gk, k -> new ArrayList<Series>()).add(s);
                groupLabels.putIfAbsent(gk, labels);
            }
            List<Series> out = new ArrayList<Series>();
            for (Map.Entry<String, List<Series>> e : groups.entrySet()) {
                List<Series> list = e.getValue();
                double value;
                switch (name) {
                    case "sum":
                        value = 0;
                        for (Series s : list) value += s.value();
                        break;
                    case "avg":
                        value = 0;
                        for (Series s : list) value += s.value();
                        value = list.isEmpty() ? 0 : value / list.size();
                        break;
                    case "min":
                        value = Double.POSITIVE_INFINITY;
                        for (Series s : list) value = Math.min(value, s.value());
                        break;
                    case "max":
                        value = Double.NEGATIVE_INFINITY;
                        for (Series s : list) value = Math.max(value, s.value());
                        break;
                    case "count":
                        value = list.size();
                        break;
                    default:
                        throw new QueryParseException("不支持的聚合: " + name);
                }
                out.add(new Series(groupLabels.get(e.getKey()), value, time));
            }
            return out;
        }
    }

    private static final class BinaryExpr implements Expr {
        final String op;
        final Expr left;
        final Expr right;

        BinaryExpr(String op, Expr left, Expr right) {
            this.op = op;
            this.left = left;
            this.right = right;
        }

        @Override
        public List<Series> evalInstant(TsdbMetricQuery q, long time) {
            if ("or".equals(op) || "or".toLowerCase().equals(op)) {
                Map<String, Series> merged = new LinkedHashMap<String, Series>();
                for (Series s : left.evalInstant(q, time)) merged.put(s.seriesKey(), s);
                for (Series s : right.evalInstant(q, time)) merged.putIfAbsent(s.seriesKey(), s);
                return new ArrayList<Series>(merged.values());
            }
            boolean leftNum = left instanceof NumberExpr;
            boolean rightNum = right instanceof NumberExpr;
            if (leftNum && rightNum) {
                double l = ((NumberExpr) left).value;
                double r = ((NumberExpr) right).value;
                double v = applyScalar(op, l, r);
                return Collections.singletonList(new Series(
                        Collections.<String, String>emptyMap(), v, time));
            }
            if (leftNum || rightNum) {
                double scalar = leftNum ? ((NumberExpr) left).value : ((NumberExpr) right).value;
                Expr vectorExpr = leftNum ? right : left;
                List<Series> vec = vectorExpr.evalInstant(q, time);
                List<Series> out = new ArrayList<Series>();
                for (Series s : vec) {
                    double l = leftNum ? scalar : s.value();
                    double r = leftNum ? s.value() : scalar;
                    if (isComparison(op)) {
                        if (compare(op, l, r)) {
                            out.add(s);
                        }
                    } else {
                        out.add(new Series(s.labels(), arithmetic(op, l, r), time));
                    }
                }
                return out;
            }
            List<Series> lv = left.evalInstant(q, time);
            List<Series> rv = right.evalInstant(q, time);
            Map<String, Series> rightByKey = new LinkedHashMap<String, Series>();
            for (Series s : rv) {
                rightByKey.put(s.seriesKey(), s);
            }
            List<Series> out = new ArrayList<Series>();
            if ("and".equalsIgnoreCase(op)) {
                for (Series s : lv) {
                    if (rightByKey.containsKey(s.seriesKey())) {
                        out.add(s);
                    }
                }
                return out;
            }
            for (Series s : lv) {
                Series other = rightByKey.get(s.seriesKey());
                if (other == null) {
                    continue;
                }
                if (isComparison(op)) {
                    if (compare(op, s.value(), other.value())) {
                        out.add(s);
                    }
                } else {
                    out.add(new Series(s.labels(), arithmetic(op, s.value(), other.value()), time));
                }
            }
            return out;
        }

        private static boolean isComparison(String op) {
            return ">".equals(op) || "<".equals(op) || ">=".equals(op)
                    || "<=".equals(op) || "==".equals(op) || "!=".equals(op);
        }

        private static boolean compare(String op, double l, double r) {
            switch (op) {
                case ">": return l > r;
                case "<": return l < r;
                case ">=": return l >= r;
                case "<=": return l <= r;
                case "==": return Double.compare(l, r) == 0;
                case "!=": return Double.compare(l, r) != 0;
                default: throw new QueryParseException("未知比较符: " + op);
            }
        }

        private static double arithmetic(String op, double l, double r) {
            switch (op) {
                case "+": return l + r;
                case "-": return l - r;
                case "*": return l * r;
                case "/": return l / r;
                default: throw new QueryParseException("未知运算符: " + op);
            }
        }

        private static double applyScalar(String op, double l, double r) {
            if (isComparison(op)) {
                return compare(op, l, r) ? 1.0d : 0.0d;
            }
            return arithmetic(op, l, r);
        }
    }

    // ==================== 词法/语法解析 ====================

    private static String labelKey(Map<String, String> labels) {
        List<String> names = new ArrayList<String>(labels.keySet());
        Collections.sort(names);
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) sb.append(',');
            sb.append(n).append('=').append(labels.get(n));
        }
        return sb.toString();
    }

    private static Expr parse(String promql) {
        if (promql == null || promql.trim().isEmpty()) {
            throw new QueryParseException("promql 不能为空");
        }
        List<Token> tokens = tokenize(promql);
        Parser parser = new Parser(tokens);
        Expr expr = parser.parseExpr();
        if (!parser.atEnd()) {
            throw new QueryParseException("表达式尾部有多余内容: " + parser.peek().text);
        }
        return expr;
    }

    private static final class Token {
        final String type;
        final String text;

        Token(String type, String text) {
            this.type = type;
            this.text = text;
        }
    }

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<Token>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                StringBuilder sb = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < n) {
                    char ch = s.charAt(i++);
                    if (ch == '\\' && i < n) {
                        char esc = s.charAt(i++);
                        if (esc == 'n') sb.append('\n');
                        else if (esc == 't') sb.append('\t');
                        else sb.append(esc);
                    } else if (ch == quote) {
                        closed = true;
                        break;
                    } else {
                        sb.append(ch);
                    }
                }
                if (!closed) {
                    throw new QueryParseException("字符串未闭合");
                }
                out.add(new Token("STRING", sb.toString()));
                continue;
            }
            if (Character.isDigit(c)
                    || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int start = i;
                boolean dot = false;
                while (i < n && (Character.isDigit(s.charAt(i))
                        || (!dot && s.charAt(i) == '.'))) {
                    if (s.charAt(i) == '.') dot = true;
                    i++;
                }
                out.add(new Token("NUMBER", s.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == ':') {
                int start = i;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i))
                        || s.charAt(i) == '_' || s.charAt(i) == ':' || s.charAt(i) == '.')) {
                    i++;
                }
                out.add(new Token("IDENT", s.substring(start, i)));
                continue;
            }
            char next = i + 1 < n ? s.charAt(i + 1) : '\0';
            if ((c == '>' || c == '<' || c == '=' || c == '!') && next == '=') {
                out.add(new Token("OP", "" + c + next));
                i += 2;
                continue;
            }
            if (c == '=' && next == '~') {
                out.add(new Token("OP", "=~"));
                i += 2;
                continue;
            }
            if (c == '!' && next == '~') {
                out.add(new Token("OP", "!~"));
                i += 2;
                continue;
            }
            if ("+-*/><=~".indexOf(c) >= 0) {
                out.add(new Token("OP", String.valueOf(c)));
                i++;
                continue;
            }
            if ("{}()[],".indexOf(c) >= 0) {
                out.add(new Token("PUNCT", String.valueOf(c)));
                i++;
                continue;
            }
            throw new QueryParseException("无法识别的字符: " + c);
        }
        out.add(new Token("EOF", ""));
        return out;
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int pos;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        boolean atEnd() {
            return peek().type.equals("EOF");
        }

        Token peek() {
            return tokens.get(pos);
        }

        Token peek(int offset) {
            int p = pos + offset;
            return p < tokens.size() ? tokens.get(p) : tokens.get(tokens.size() - 1);
        }

        Token next() {
            Token t = tokens.get(pos);
            if (!t.type.equals("EOF")) pos++;
            return t;
        }

        boolean matchPunct(String p) {
            if (peek().type.equals("PUNCT") && peek().text.equals(p)) {
                pos++;
                return true;
            }
            return false;
        }

        void expectPunct(String p) {
            if (!matchPunct(p)) {
                throw new QueryParseException("期望 '" + p + "'，实际: " + peek().text);
            }
        }

        boolean isOp(String op) {
            return peek().type.equals("OP") && peek().text.equals(op);
        }

        boolean matchOp(String op) {
            if (isOp(op)) {
                pos++;
                return true;
            }
            return false;
        }

        Expr parseExpr() {
            return parseOr();
        }

        Expr parseOr() {
            Expr left = parseAnd();
            while (peek().type.equals("IDENT") && "or".equalsIgnoreCase(peek().text)) {
                next();
                left = new BinaryExpr("or", left, parseAnd());
            }
            return left;
        }

        Expr parseAnd() {
            Expr left = parseComparison();
            while (peek().type.equals("IDENT") && "and".equalsIgnoreCase(peek().text)) {
                next();
                left = new BinaryExpr("and", left, parseComparison());
            }
            return left;
        }

        Expr parseComparison() {
            Expr left = parseAddSub();
            if (peek().type.equals("OP") && (">".equals(peek().text) || "<".equals(peek().text)
                    || ">=".equals(peek().text) || "<=".equals(peek().text)
                    || "==".equals(peek().text) || "!=".equals(peek().text))) {
                String op = next().text;
                return new BinaryExpr(op, left, parseAddSub());
            }
            return left;
        }

        Expr parseAddSub() {
            Expr left = parseMulDiv();
            while (isOp("+") || isOp("-")) {
                String op = next().text;
                left = new BinaryExpr(op, left, parseMulDiv());
            }
            return left;
        }

        Expr parseMulDiv() {
            Expr left = parseUnary();
            while (isOp("*") || isOp("/")) {
                String op = next().text;
                left = new BinaryExpr(op, left, parseUnary());
            }
            return left;
        }

        Expr parseUnary() {
            if (matchOp("-")) {
                return new UnaryExpr("-", parseUnary());
            }
            if (matchOp("+")) {
                return parseUnary();
            }
            return parsePrimary();
        }

        Expr parsePrimary() {
            Token t = peek();
            if (t.type.equals("NUMBER")) {
                next();
                return new NumberExpr(Double.parseDouble(t.text));
            }
            if (matchPunct("(")) {
                Expr e = parseExpr();
                expectPunct(")");
                return e;
            }
            if (!t.type.equals("IDENT")) {
                throw new QueryParseException("无法解析表达式片段: " + t.text);
            }
            String name = t.text;
            // 聚合函数：sum/avg/min/max/count，后跟 '(' 或 'by'
            if (isAgg(name) && (peek(1).text.equals("(") || "by".equalsIgnoreCase(peek(1).text))) {
                return parseAgg(name);
            }
            if (isFunc(name) && peek(1).text.equals("(")) {
                next();
                expectPunct("(");
                Expr arg = parseExpr();
                expectPunct(")");
                if ("scalar".equals(name)) {
                    return new FuncExpr(name, arg);
                }
                if (!(arg instanceof SelectorExpr)) {
                    throw new QueryParseException(name + "() 的参数必须是区间向量选择器");
                }
                return new FuncExpr(name, arg);
            }
            // 向量选择器：metric{...}[...]
            next();
            SelectorExpr sel = new SelectorExpr(name, new ArrayList<LabelMatcher>());
            if (matchPunct("{")) {
                if (!matchPunct("}")) {
                    while (true) {
                        Token label = next();
                        if (!label.type.equals("IDENT")) {
                            throw new QueryParseException("标签名非法: " + label.text);
                        }
                        Token op = next();
                        if (!op.type.equals("OP") || (!"=".equals(op.text)
                                && !"!=".equals(op.text) && !"=~".equals(op.text)
                                && !"!~".equals(op.text))) {
                            throw new QueryParseException("标签匹配符非法: " + op.text);
                        }
                        Token val = next();
                        if (!val.type.equals("STRING")) {
                            throw new QueryParseException("标签值必须是字符串: " + val.text);
                        }
                        sel.matchers.add(new LabelMatcher(label.text, op.text, val.text));
                        if (matchPunct(",")) {
                            continue;
                        }
                        expectPunct("}");
                        break;
                    }
                }
            }
            if (matchPunct("[")) {
                sel.rangeMillis = parseDuration();
                expectPunct("]");
            }
            return sel;
        }

        private Expr parseAgg(String name) {
            next(); // agg name
            List<String> by = new ArrayList<String>();
            if (peek().type.equals("IDENT") && "by".equalsIgnoreCase(peek().text)) {
                next();
                parseByList(by);
                Expr inner = parseParenthesizedOrPrimary();
                return new AggExpr(name, by, inner);
            }
            if ("without".equalsIgnoreCase(peek().text)) {
                throw new QueryParseException("不支持 without 聚合修饰符");
            }
            expectPunct("(");
            Expr inner = parseExpr();
            expectPunct(")");
            if (peek().type.equals("IDENT") && "by".equalsIgnoreCase(peek().text)) {
                next();
                parseByList(by);
            }
            return new AggExpr(name, by, inner);
        }

        private Expr parseParenthesizedOrPrimary() {
            if (!matchPunct("(")) {
                // sum by (job) m 语法不合法；必须括号包住被聚合表达式
                throw new QueryParseException("聚合 by 后必须是 (expr)");
            }
            Expr inner = parseExpr();
            expectPunct(")");
            return inner;
        }

        private void parseByList(List<String> by) {
            expectPunct("(");
            if (matchPunct(")")) {
                return;
            }
            while (true) {
                Token label = next();
                if (!label.type.equals("IDENT")) {
                    throw new QueryParseException("by 标签名非法: " + label.text);
                }
                by.add(label.text);
                if (matchPunct(",")) {
                    continue;
                }
                expectPunct(")");
                break;
            }
        }

        private long parseDuration() {
            long total = 0;
            boolean any = false;
            while (true) {
                if (!peek().type.equals("NUMBER")) {
                    break;
                }
                String num = next().text;
                Token unitTok = peek();
                if (!unitTok.type.equals("IDENT")) {
                    throw new QueryParseException("区间缺少时间单位");
                }
                String unit = next().text;
                double value;
                try {
                    value = Double.parseDouble(num);
                } catch (NumberFormatException e) {
                    throw new QueryParseException("非法时长: " + num);
                }
                long mult;
                switch (unit) {
                    case "ms": mult = 1L; break;
                    case "s": mult = 1000L; break;
                    case "m": mult = 60_000L; break;
                    case "h": mult = 3_600_000L; break;
                    case "d": mult = 86_400_000L; break;
                    case "w": mult = 7L * 86_400_000L; break;
                    case "y": mult = 365L * 86_400_000L; break;
                    default:
                        throw new QueryParseException("未知时长单位: " + unit);
                }
                total += (long) (value * mult);
                any = true;
            }
            if (!any) {
                throw new QueryParseException("区间为空");
            }
            return total;
        }

        private static boolean isAgg(String name) {
            return "sum".equals(name) || "avg".equals(name) || "min".equals(name)
                    || "max".equals(name) || "count".equals(name);
        }

        private static boolean isFunc(String name) {
            return "rate".equals(name) || "irate".equals(name) || "increase".equals(name)
                    || "delta".equals(name) || "scalar".equals(name);
        }
    }

    private static final class QueryParseException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        QueryParseException(String message) {
            super(message);
        }
    }
}
