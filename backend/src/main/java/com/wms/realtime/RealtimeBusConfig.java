package com.wms.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.messaging.simp.SimpMessagingTemplate;

/** wms.realtime.bus: redis (default, any number of backends) or memory (one backend: tests, local runs). */
@Configuration
public class RealtimeBusConfig {

    @Bean
    public RealtimeBus realtimeBus(@Value("${wms.realtime.bus:redis}") String bus, ObjectProvider<StringRedisTemplate> redis,
                                   ObjectMapper json, SimpMessagingTemplate broker) {
        return "memory".equalsIgnoreCase(bus) ? new RealtimeBus.Local(broker) : new RealtimeBus.Redis(redis.getObject(), json, broker);
    }

    /** Listens on the realtime channel when the bus is Redis. */
    @Bean
    @ConditionalOnProperty(name = "wms.realtime.bus", havingValue = "redis", matchIfMissing = true)
    public RedisMessageListenerContainer realtimeListener(RealtimeBus bus, RedisConnectionFactory factory) {
        RedisMessageListenerContainer c = new RedisMessageListenerContainer();
        c.setConnectionFactory(factory);
        RealtimeBus.Redis r = (RealtimeBus.Redis) bus;
        c.addMessageListener((message, pattern) -> r.onMessage(message.getBody()), new ChannelTopic(RealtimeBus.Redis.CHANNEL));
        return c;
    }
}
