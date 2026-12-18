package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.order.repository.OrderUpdateCursorRepository;
import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Service
@Profile("postgres & events & order-updates")
@RequiredArgsConstructor
@Slf4j
public class OrderUpdateStream {
    private static final Duration LIFETIME = Duration.ofMinutes(2);
    private static final Duration POLL = Duration.ofSeconds(2);
    private static final Duration HEARTBEAT = Duration.ofSeconds(10);
    private static final int MAX_STREAMS = 64;
    private static final int MAX_PER_ACCOUNT = 4;

    private final RefreshTokenService sessions;
    private final OperationalOrderService orders;
    private final OrderUpdateCursorRepository cursors;
    private final Map<Thread, Long> streams = new HashMap<>();
    private boolean closing;

    public SseEmitter subscribe(String cookie, long restaurantId, String lastEventId) {
        long userId = authorize(cookie, restaurantId);
        String cursor = lastEventId != null && lastEventId.length() == 36 ? lastEventId : null;
        var emitter = new SseEmitter(LIFETIME.toMillis());
        var worker = Thread.ofVirtual().name("order-updates").unstarted(() -> send(emitter, cookie, restaurantId, cursor));
        emitter.onCompletion(worker::interrupt);
        emitter.onError(error -> worker.interrupt());
        emitter.onTimeout(worker::interrupt);
        synchronized (streams) {
            if (closing) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
            if (streams.size() >= MAX_STREAMS || streams.values().stream().filter(id -> id == userId).count() >= MAX_PER_ACCOUNT) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            }
            streams.put(worker, userId);
            worker.start();
        }
        return emitter;
    }

    private long authorize(String cookie, long restaurantId) {
        long userId = sessions.requireActiveBrowserSession(cookie).getUser().getId();
        if (!orders.canReadUpdates(userId, restaurantId)) {
            throw new AccessDeniedException("La sede no está disponible en esta sesión.");
        }
        return userId;
    }

    private void send(SseEmitter emitter, String cookie, long restaurantId, String cursor) {
        try {
            long opened = System.nanoTime();
            long lastSend = opened - HEARTBEAT.toNanos();
            boolean first = true;
            while (!Thread.currentThread().isInterrupted() && System.nanoTime() - opened < LIFETIME.toNanos()) {
                String current = cursors.current(restaurantId);
                boolean changed = !current.equals(cursor);
                if (changed || System.nanoTime() - lastSend >= HEARTBEAT.toNanos()) {
                    authorize(cookie, restaurantId);
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    var frame = SseEmitter.event();
                    if (first) {
                        frame.reconnectTime(5000);
                    }
                    if (changed) {
                        frame.id(current).name("orders-invalidated").data("{}");
                    } else {
                        frame.comment("heartbeat");
                    }
                    emitter.send(frame);
                    cursor = current;
                    lastSend = System.nanoTime();
                    first = false;
                }
                Thread.sleep(POLL);
            }
            emitter.complete();
        } catch (AuthenticationException | AccessDeniedException | InterruptedException ignored) {
            emitter.complete();
        } catch (IOException ignored) {
            // The servlet container handles the failed write and completes the async request.
        } catch (RuntimeException error) {
            log.warn("Order update stream closed after {}", error.getClass().getSimpleName());
            emitter.complete();
        } finally {
            synchronized (streams) {
                streams.remove(Thread.currentThread());
            }
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void close() {
        synchronized (streams) {
            closing = true;
            streams.keySet().forEach(Thread::interrupt);
        }
    }
}
