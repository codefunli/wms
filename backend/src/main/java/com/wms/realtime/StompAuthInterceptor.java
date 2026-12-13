package com.wms.realtime;

import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.JwtService;
import java.security.Principal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

/**
 * Authenticates STOMP CONNECT with "Authorization: Bearer <access token>" and checks every SUBSCRIBE: warehouse
 * topics need access to that warehouse plus the permission of the screen that listens; the personal queue is open
 * to the signed-in user only (Spring routes /user/queue/… to the principal's own session).
 */
@Component
public class StompAuthInterceptor implements ChannelInterceptor {

    private static final Pattern WAREHOUSE_TOPIC = Pattern.compile("^/topic/warehouses/(\\d+)/(tasks|alerts)$");

    /** The STOMP session's user; its name (the user id) addresses /user/{id}/queue/… destinations. */
    public record StompUser(AuthenticatedUser user) implements Principal {
        @Override
        public String getName() {
            return String.valueOf(user.id());
        }
    }

    private final JwtService jwt;

    public StompAuthInterceptor(JwtService jwt) {
        this.jwt = jwt;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor acc = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (acc == null || acc.getCommand() == null) {
            return message;
        }
        if (acc.getCommand() == StompCommand.CONNECT) {
            String header = acc.getFirstNativeHeader("Authorization");
            AuthenticatedUser user = header != null && header.startsWith("Bearer ")
                    ? jwt.verify(header.substring(7)).orElse(null) : null;
            if (user == null) {
                throw new MessageDeliveryException("UNAUTHORIZED");
            }
            acc.setUser(new StompUser(user));
        } else if (acc.getCommand() == StompCommand.SUBSCRIBE) {
            if (!(acc.getUser() instanceof StompUser su) || !allowed(su.user(), acc.getDestination())) {
                throw new MessageDeliveryException("FORBIDDEN");
            }
        } else if (acc.getCommand() == StompCommand.SEND) {
            // Clients only listen; nothing is accepted from them
            throw new MessageDeliveryException("FORBIDDEN");
        }
        return message;
    }

    static boolean allowed(AuthenticatedUser user, String destination) {
        if (destination == null) {
            return false;
        }
        if (destination.equals("/user/queue/notifications")) {
            return true;
        }
        Matcher m = WAREHOUSE_TOPIC.matcher(destination);
        if (!m.matches() || !user.canAccessWarehouse(Long.valueOf(m.group(1)))) {
            return false;
        }
        return m.group(2).equals("tasks")
                ? user.permissions().contains("TASK_VIEW") || user.permissions().contains("TASK_EXECUTE")
                : user.permissions().contains("INVENTORY_VIEW");
    }
}
