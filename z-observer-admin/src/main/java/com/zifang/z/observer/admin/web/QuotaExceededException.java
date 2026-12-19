package com.zifang.z.observer.admin.web;

import org.springframework.http.HttpStatus;

/** 写入配额超限：413 单批过大 / 429 每分钟速率超限。 */
public class QuotaExceededException extends RuntimeException {

    private final HttpStatus status;
    private final long retryAfterSeconds;

    public QuotaExceededException(HttpStatus status, String message, long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus status() {
        return status;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
