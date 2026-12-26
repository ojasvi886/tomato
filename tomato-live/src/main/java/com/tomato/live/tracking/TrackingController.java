package com.tomato.live.tracking;

import com.tomato.live.orders.FoodOrder;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.annotation.PreDestroy;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController
@SecurityRequirement(name="bearerAuth")
public class TrackingController {
    private final TrackingService tracking;
    private final long heartbeatMs;
    private final ExecutorService trackingExecutor = Executors.newCachedThreadPool();
    public TrackingController(TrackingService tracking,
            @org.springframework.beans.factory.annotation.Value("${tracking.heartbeat-ms:15000}") long heartbeatMs) {
        this.tracking = tracking;
        this.heartbeatMs = heartbeatMs;
    }

    @GetMapping(path="/api/orders/{id}/track", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary="Stream live order tracking", description="Emits a snapshot first, then status/location/eta/delay events. "
            + "Persisted events include SSE IDs. Reconnect with Last-Event-ID to replay later events; heartbeat comments arrive every 15 seconds.")
    public SseEmitter track(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(name="Last-Event-ID", required=false) String lastEventId) {
        UUID actor = UUID.fromString(jwt.getSubject());
        FoodOrder order = tracking.authorize(id, actor, jwt.getClaimAsString("role"));
        long cursor = parseCursor(lastEventId);
        SseEmitter emitter = new SseEmitter(30L * 60 * 1000);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicReference<Future<?>> streamTask = new AtomicReference<>();
        Runnable stopStream = () -> {
            connected.set(false);
            Future<?> task = streamTask.get();
            if (task != null) task.cancel(true);
        };
        emitter.onCompletion(stopStream);
        emitter.onTimeout(() -> {
            stopStream.run();
            emitter.complete();
        });
        emitter.onError(error -> stopStream.run());
        try {
            var snapshot = new java.util.LinkedHashMap<String, Object>();
            snapshot.put("order_id", id);
            snapshot.put("status", order.getStatus().name());
            snapshot.put("rider_assigned", order.getAssignedRiderId() != null);
            long eta = tracking.etaSeconds(order);
            if (eta >= 0) { snapshot.put("eta_seconds", eta); snapshot.put("eta_estimated", true); }
            emitter.send(SseEmitter.event().name("snapshot").data(snapshot));
        } catch (Exception e) {
            connected.set(false);
            // A client can disconnect while the initial snapshot is being written.
            // The response may already be unusable, so do not re-dispatch this as an API error.
            return emitter;
        }
        final long[] last = {cursor};
        streamTask.set(trackingExecutor.submit(() -> {
            try {
                long heartbeatAt = System.currentTimeMillis();
                while (connected.get() && !Thread.currentThread().isInterrupted()) {
                    var events = tracking.eventsAfter(id, last[0]);
                    for (var event : events) {
                        emitter.send(SseEmitter.event().id(Long.toString(event.id())).name(event.type()).data(event.payload()));
                        last[0] = event.id();
                    }
                    if (System.currentTimeMillis() - heartbeatAt > heartbeatMs) {
                        emitter.send(SseEmitter.event().comment("heartbeat"));
                        heartbeatAt = System.currentTimeMillis();
                    }
                    if (connected.get()) Thread.sleep(1000);
                }
            } catch (Exception e) {
                connected.set(false);
                // send() fails when the client closes its stream. Completing a broken
                // response raises another exception and incorrectly reaches API advice.
            } finally {
                connected.set(false);
            }
        }));
        return emitter;
    }

    @PreDestroy
    void stopTrackingStreams() {
        trackingExecutor.shutdownNow();
    }
    private long parseCursor(String value) {
        try { return value == null ? 0 : Math.max(0, Long.parseLong(value)); }
        catch (NumberFormatException e) { return 0; }
    }
}
