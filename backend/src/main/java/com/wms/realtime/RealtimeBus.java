package com.wms.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

/**
 * Carries realtime messages to the browsers connected to any backend (design doc 8.22). Each backend keeps its own
 * in-memory STOMP broker for the sockets connected to it; with several backends a message raised on one of them
 * goes through Redis pub/sub to all of them, and each delivers it to its own sockets.
 */
public interface RealtimeBus {

    /** Sends to a destination (topic) or, when user is set, to that user's queue. */
    void publish(String destination, String user, Object payload);

    /** One backend only (tests, local runs): straight to the local broker. */
    final class Local implements RealtimeBus {

        private final SimpMessagingTemplate broker;

        public Local(SimpMessagingTemplate broker) {
            this.broker = broker;
        }

        @Override
        public void publish(String destination, String user, Object payload) {
            deliver(broker, destination, user, payload);
        }
    }

    /** Several backends: every message is published on one Redis channel that every backend listens to. */
    final class Redis implements RealtimeBus {

        public static final String CHANNEL = "wms:realtime";
        private static final Logger log = LoggerFactory.getLogger(Redis.class);

        private final StringRedisTemplate redis;
        private final ObjectMapper json;
        private final SimpMessagingTemplate broker;

        public Redis(StringRedisTemplate redis, ObjectMapper json, SimpMessagingTemplate broker) {
            this.redis = redis;
            this.json = json;
            this.broker = broker;
        }

        @Override
        public void publish(String destination, String user, Object payload) {
            ObjectNode m = json.createObjectNode();
            m.put("d", destination);
            if (user != null) {
                m.put("u", user);
            }
            m.set("p", json.valueToTree(payload));
            try {
                redis.convertAndSend(CHANNEL, json.writeValueAsString(m));
            } catch (Exception e) {
                // Redis down: at least the browsers connected here get it (screens also poll)
                log.warn("Realtime publish through Redis failed, delivering locally only: {}", e.toString());
                deliver(broker, destination, user, payload);
            }
        }

        /** A message from the channel (raised here or on another backend): deliver it to the sockets connected here. */
        public void onMessage(byte[] body) {
            try {
                JsonNode m = json.readTree(new String(body, StandardCharsets.UTF_8));
                deliver(broker, m.path("d").asText(), m.hasNonNull("u") ? m.get("u").asText() : null, m.get("p"));
            } catch (Exception e) {
                log.warn("Bad realtime message on {}: {}", CHANNEL, e.toString());
            }
        }
    }

    private static void deliver(SimpMessagingTemplate broker, String destination, String user, Object payload) {
        if (user != null) {
            broker.convertAndSendToUser(user, destination, payload);
        } else {
            broker.convertAndSend(destination, payload);
        }
    }
}
