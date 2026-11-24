package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.common.GroupJson;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 单实例群事件通知；持久消息通过 seq 补拉，临时生成片段无需重放。 */
@Service
public class GroupEventHub {

    private final Map<String, Set<Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final ExecutorService sender = new ThreadPoolExecutor(
        2,
        4,
        30,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(500),
        runnable -> {
            Thread thread = new Thread(runnable, "group-events");
            thread.setDaemon(true);
            return thread;
        }
    );

    public SseEmitter subscribe(String groupId, String userId) {
        Set<Subscription> group = subscriptions.computeIfAbsent(groupId, key -> ConcurrentHashMap.newKeySet());
        if (
            group.size() >= 150 ||
            group
                .stream()
                .filter(item -> item.userId.equals(userId))
                .count() >=
            3
        ) {
            throw new com.shanyangcode.infinitechatagent.Exception.BusinessException(
                com.shanyangcode.infinitechatagent.common.ErrorCode.SYSTEM_BUSY,
                "实时连接过多，请关闭多余页面"
            );
        }
        SseEmitter emitter = new SseEmitter(45_000L);
        Subscription subscription = new Subscription(groupId, userId, emitter);
        group.add(subscription);
        emitter.onCompletion(subscription::remove);
        emitter.onTimeout(() -> {
            subscription.remove();
            emitter.complete();
        });
        emitter.onError(error -> subscription.remove());
        subscription.enqueue("ready", Map.of("groupId", groupId));
        return emitter;
    }

    public void publish(String groupId, String event, Object value) {
        publishPrivate(groupId, null, event, value);
    }

    public void publishPrivate(String groupId, String userId, String event, Object value) {
        for (Subscription subscription : subscriptions.getOrDefault(groupId, Set.of())) {
            if (userId == null || userId.equals(subscription.userId)) subscription.enqueue(event, value);
        }
    }

    public void disconnect(String groupId, String userId) {
        for (Subscription subscription : subscriptions.getOrDefault(groupId, Set.of())) {
            if (userId.equals(subscription.userId)) {
                subscription.remove();
                subscription.emitter.complete();
            }
        }
    }

    public void disconnectUser(String userId) {
        subscriptions.keySet().forEach(groupId -> disconnect(groupId, userId));
    }

    @PreDestroy
    public void close() {
        subscriptions.values().forEach(group -> group.forEach(item -> item.emitter.complete()));
        subscriptions.clear();
        sender.shutdownNow();
    }

    private final class Subscription {

        private final String groupId;
        private final String userId;
        private final SseEmitter emitter;
        private final ArrayDeque<SseEmitter.SseEventBuilder> pending = new ArrayDeque<>();
        private boolean draining;
        private boolean closed;

        private Subscription(String groupId, String userId, SseEmitter emitter) {
            this.groupId = groupId;
            this.userId = userId;
            this.emitter = emitter;
        }

        private synchronized void enqueue(String event, Object value) {
            if (closed) return;
            if (pending.size() >= 100) {
                remove();
                emitter.complete();
                return;
            }
            pending.add(SseEmitter.event().name(event).data(GroupJson.write(value), MediaType.APPLICATION_JSON));
            if (!draining) {
                draining = true;
                try {
                    sender.execute(this::drain);
                } catch (RejectedExecutionException e) {
                    remove();
                    emitter.complete();
                }
            }
        }

        private void drain() {
            while (true) {
                SseEmitter.SseEventBuilder event;
                synchronized (this) {
                    event = pending.poll();
                    if (closed || event == null) {
                        draining = false;
                        return;
                    }
                }
                try {
                    emitter.send(event);
                } catch (IOException | IllegalStateException e) {
                    remove();
                    return;
                }
            }
        }

        private synchronized void remove() {
            closed = true;
            pending.clear();
            Set<Subscription> group = subscriptions.get(groupId);
            if (group != null) group.remove(this);
        }
    }
}
