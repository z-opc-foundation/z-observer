package com.zifang.z.observer.admin.web;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(IngestQuotaProperties.class)
public class IngestQuotaConfiguration {

    @Bean
    public IngestQuota ingestQuota(IngestQuotaProperties props) {
        return new IngestQuota(props.getMaxBatchEvents(), props.getMaxEventsPerMinute());
    }
}
