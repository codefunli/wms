package com.wms.realtime;

import com.wms.realtime.NotificationService.Page;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own notifications (bell in the top bar). No permission needed beyond being signed in. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public Page list(@RequestParam(defaultValue = "false") boolean unreadOnly, @RequestParam(defaultValue = "20") int limit) {
        return notifications.mine(unreadOnly, limit);
    }

    @PostMapping("/{id}/read")
    public Map<String, Integer> read(@PathVariable Long id) {
        return Map.of("unread", notifications.markRead(id));
    }

    @PostMapping("/read-all")
    public Map<String, Integer> readAll() {
        return Map.of("unread", notifications.markAllRead());
    }
}
