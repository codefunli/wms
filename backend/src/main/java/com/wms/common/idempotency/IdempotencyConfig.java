package com.wms.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.common.error.GlobalExceptionHandler;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** wms.idempotency.store = redis (default) | memory; wms.idempotency.ttl = how long responses are kept (24h). */
@Configuration
public class IdempotencyConfig {

    @Bean
    public IdempotencyStore idempotencyStore(@Value("${wms.idempotency.store:redis}") String store,
                                             org.springframework.beans.factory.ObjectProvider<StringRedisTemplate> redis,
                                             ObjectMapper json) {
        return "memory".equalsIgnoreCase(store) ? new MemoryIdempotencyStore() : new RedisIdempotencyStore(redis.getObject(), json);
    }

    @Bean
    public IdempotencyFilter idempotencyFilter(IdempotencyStore store, GlobalExceptionHandler errors, ObjectMapper json,
                                               @Value("${wms.idempotency.ttl:24h}") Duration ttl) {
        return new IdempotencyFilter(store, errors, json, ttl);
    }

    /** Runs inside the security chain (after the JWT filter, it needs the user), not as a plain servlet filter. */
    @Bean
    public FilterRegistrationBean<IdempotencyFilter> idempotencyFilterRegistration(IdempotencyFilter filter) {
        FilterRegistrationBean<IdempotencyFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }
}
