package com.eggprompt.backend.finance;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.DeferredResult;

@Component
public class FinanceChanges {
    private final Map<String, Channel> channels = new ConcurrentHashMap<>();

    public record Cursor(UUID version) {}

    private static class Channel {
        Cursor cursor = new Cursor(UUID.randomUUID());
        final Set<DeferredResult<Cursor>> listeners = ConcurrentHashMap.newKeySet();
    }

    // The cursor closes the gap between receiving an event and subscribing again.
    public DeferredResult<Cursor> listen(String farm, UUID previous) {
        Channel channel = channels.computeIfAbsent(farm, key -> new Channel());
        synchronized (channel) {
            var response = new DeferredResult<Cursor>(45000L, channel.cursor);
            if (!channel.cursor.version().equals(previous)) {
                response.setResult(channel.cursor);
            } else {
                channel.listeners.add(response);
                response.onCompletion(() -> channel.listeners.remove(response));
            }
            return response;
        }
    }

    public void publish(String farm) {
        Channel channel = channels.computeIfAbsent(farm, key -> new Channel());
        Cursor next = new Cursor(UUID.randomUUID());
        List<DeferredResult<Cursor>> waiting;
        synchronized (channel) {
            channel.cursor = next;
            waiting = List.copyOf(channel.listeners);
            channel.listeners.clear();
        }
        waiting.forEach(result -> result.setResult(next));
    }
}
