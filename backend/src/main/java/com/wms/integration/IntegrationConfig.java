package com.wms.integration;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class IntegrationConfig {

    /**
     * The API key filter runs inside the security chain only. Registered as a plain servlet filter too, it would run
     * first, mark the request as filtered, and the chain would then skip it after resetting the security context.
     */
    @Bean
    public FilterRegistrationBean<ApiKeyAuthFilter> apiKeyFilterRegistration(ApiKeyAuthFilter filter) {
        FilterRegistrationBean<ApiKeyAuthFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    /** Counts in Redis like the idempotency store, so all servers share one limit; memory when that store is memory. */
    @Bean
    public RateLimiter rateLimiter(@Value("${wms.idempotency.store:redis}") String store,
                                   ObjectProvider<StringRedisTemplate> redis) {
        return "memory".equalsIgnoreCase(store) ? new RateLimiter.Memory() : new RateLimiter.Redis(redis.getObject());
    }
}
