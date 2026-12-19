package com.zifang.z.observer.admin.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 日志写入配额（{@code z.observer.quota.*}）。0 表示不限制。 */
@ConfigurationProperties(prefix = "z.observer.quota")
public class IngestQuotaProperties {

    /** 每分钟最多接收的事件数。 */
    private long maxEventsPerMinute = 60000L;

    /** 单次 HTTP 写入请求最多事件数。 */
    private int maxBatchEvents = 10000;

    public long getMaxEventsPerMinute() {
        return maxEventsPerMinute;
    }

    public void setMaxEventsPerMinute(long maxEventsPerMinute) {
        this.maxEventsPerMinute = maxEventsPerMinute;
    }

    public int getMaxBatchEvents() {
        return maxBatchEvents;
    }

    public void setMaxBatchEvents(int maxBatchEvents) {
        this.maxBatchEvents = maxBatchEvents;
    }
}
