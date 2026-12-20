package com.zifang.z.observer.starter.trace;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * z.observer.trace.* 配置。
 */
@ConfigurationProperties(prefix = "z.observer.trace")
public class ObserverTraceProperties {

    /** 是否注册入站链路传播过滤器. 默认 true. */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
