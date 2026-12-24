package com.tomato.live.riders;

import com.tomato.live.actors.Actor;
import com.tomato.live.actors.ActorRepository;
import com.tomato.live.api.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Duration;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderLocationService {

    private static final String RIDER_GEO_KEY = "riders:locations";
    private final ActorRepository actorRepository;
    private final StringRedisTemplate redis;
    private final long pingIntervalSeconds;
    private final com.tomato.live.tracking.TrackingService tracking;

    public RiderLocationService(ActorRepository actorRepository, StringRedisTemplate redis,
            @org.springframework.beans.factory.annotation.Value("${rider.location-ping-seconds:5}") long pingIntervalSeconds,
            com.tomato.live.tracking.TrackingService tracking) {
        this.actorRepository = actorRepository;
        this.redis = redis;
        this.pingIntervalSeconds = pingIntervalSeconds;
        this.tracking = tracking;
    }

    @Transactional
    public RiderLocationDtos.LocationResponse update(UUID riderId, UUID authenticatedId,
            String role, double latitude, double longitude) {
        if (!Actor.RIDER.equals(role) || !riderId.equals(authenticatedId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Rider token must match the path rider");
        }
        Boolean accepted = redis.opsForValue().setIfAbsent("rider:ping-window:" + riderId, "1",
                Duration.ofSeconds(pingIntervalSeconds));
        if (!Boolean.TRUE.equals(accepted)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOCATION_PING_TOO_FREQUENT",
                    "Rider location updates are limited to one every " + pingIntervalSeconds + " seconds");
        }
        Actor rider = actorRepository.findById(riderId)
                .filter(actor -> Actor.RIDER.equals(actor.getRole()) && actor.isEnabled())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider was not found"));

        Instant now = Instant.now();
        rider.recordLocation(latitude, longitude, now);
        actorRepository.save(rider);
        redis.opsForGeo().add(RIDER_GEO_KEY, new Point(longitude, latitude), riderId.toString());
        var assigned = actorRepository.findAssignedOrderIds(riderId);
        for (UUID orderId : assigned) {
            tracking.record(orderId, "location", java.util.Map.of("lat", latitude, "lng", longitude, "at", now.toString()));
            var order = tracking.authorize(orderId, riderId, Actor.RIDER);
            long eta = tracking.etaSeconds(order);
            if (eta >= 0) tracking.record(orderId, "eta", java.util.Map.of("seconds", eta, "estimated", true));
        }
        return new RiderLocationDtos.LocationResponse(latitude, longitude, now);
    }
}
