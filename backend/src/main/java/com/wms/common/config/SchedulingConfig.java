package com.wms.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Background jobs (nightly ABC). Tests switch them off with wms.scheduling.enabled=false. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "wms.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
