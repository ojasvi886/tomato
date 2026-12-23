package com.tomato.live.riders;

import com.tomato.live.actors.Actor;
import com.tomato.live.actors.ActorRepository;
import com.tomato.live.api.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderLocationService {

    private static final String RIDER_GEO_KEY = "riders:locations";
    private final ActorRepository actorRepository;
    private final StringRedisTemplate redis;

    public RiderLocationService(ActorRepository actorRepository, StringRedisTemplate redis) {
        this.actorRepository = actorRepository;
        this.redis = redis;
    }

    @Transactional
    public RiderLocationDtos.LocationResponse update(UUID riderId, UUID authenticatedId,
            String role, double latitude, double longitude) {
        if (!Actor.RIDER.equals(role) || !riderId.equals(authenticatedId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Rider token must match the path rider");
        }
        Actor rider = actorRepository.findById(riderId)
                .filter(actor -> Actor.RIDER.equals(actor.getRole()) && actor.isEnabled())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider was not found"));

        Instant now = Instant.now();
        rider.recordLocation(latitude, longitude, now);
        actorRepository.save(rider);
        redis.opsForGeo().add(RIDER_GEO_KEY, new Point(longitude, latitude), riderId.toString());
        return new RiderLocationDtos.LocationResponse(latitude, longitude, now);
    }
}
