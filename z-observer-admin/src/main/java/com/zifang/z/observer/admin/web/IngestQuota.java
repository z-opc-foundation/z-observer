package com.zifang.z.observer.admin.web;

import org.springframework.http.HttpStatus;

import java.util.function.LongSupplier;

/** 日志写入配额：单批上限 + 固定一分钟窗口事件数上限。 */
public final class IngestQuota {

    private final int maxBatchEvents;
    private final long maxEventsPerMinute;
    private final LongSupplier clock;

    private long windowStart = -1L;
    private long used;

    public IngestQuota(int maxBatchEvents, long maxEventsPerMinute) {
        this(maxBatchEvents, maxEventsPerMinute, System::currentTimeMillis);
    }

    IngestQuota(int maxBatchEvents, long maxEventsPerMinute, LongSupplier clock) {
        this.maxBatchEvents = Math.max(0, maxBatchEvents);
        this.maxEventsPerMinute = Math.max(0L, maxEventsPerMinute);
        this.clock = clock;
    }

    public static IngestQuota unlimited() {
        return new IngestQuota(0, 0L);
    }

    public synchronized void acquire(int events) {
        if (events <= 0) {
            return;
        }
        if (maxBatchEvents > 0 && events > maxBatchEvents) {
            throw new QuotaExceededException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "单批事件数超过上限: " + events + " > " + maxBatchEvents, 0L);
        }
        if (maxEventsPerMinute <= 0L) {
            return;
        }
        long now = clock.getAsLong();
        long window = now / 60000L;
        if (window != windowStart) {
            windowStart = window;
            used = 0L;
        }
        if (used + events > maxEventsPerMinute) {
            long retryAfter = Math.max(1L, 60L - ((now % 60000L) / 1000L));
            throw new QuotaExceededException(HttpStatus.TOO_MANY_REQUESTS,
                    "每分钟写入事件数超过上限: " + maxEventsPerMinute, retryAfter);
        }
        used += events;
    }

    public int maxBatchEvents() {
        return maxBatchEvents;
    }

    public long maxEventsPerMinute() {
        return maxEventsPerMinute;
    }
}
