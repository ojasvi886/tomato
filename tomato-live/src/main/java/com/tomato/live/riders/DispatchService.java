package com.tomato.live.riders;

import com.tomato.live.api.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.Comparator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;

@Service
public class DispatchService {
    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private final JdbcTemplate jdbc;
    private final boolean workerEnabled;
    private final double radiusMeters;
    private final double surgeThreshold;
    public DispatchService(JdbcTemplate jdbc, @Value("${dispatch.worker.enabled:false}") boolean workerEnabled,
            @Value("${dispatch.radius-meters:5000}") double radiusMeters,
            @Value("${dispatch.surge-pressure-threshold:2.0}") double surgeThreshold) {
        this.jdbc = jdbc;
        this.workerEnabled = workerEnabled;
        this.radiusMeters = radiusMeters;
        this.surgeThreshold = surgeThreshold;
    }

    @Scheduled(fixedDelayString = "${dispatch.poll-interval-ms:1000}")
    @Transactional
    public void dispatchDueJobs() {
        if (!workerEnabled) return;
        jdbc.update("UPDATE dispatch_offers SET state='EXPIRED', responded_at=now() WHERE state='PENDING' AND expires_at <= now()");
        jdbc.update("UPDATE dispatch_jobs j SET state='RETRY', next_attempt_at=now() "
                + "WHERE j.state='OFFERED' AND EXISTS (SELECT 1 FROM dispatch_offers o "
                + "WHERE o.order_id=j.order_id AND o.state='EXPIRED') AND NOT EXISTS "
                + "(SELECT 1 FROM dispatch_offers p WHERE p.order_id=j.order_id AND p.state='PENDING')");
        List<DispatchJob> jobs = jdbc.query("SELECT id, order_id, attempt FROM dispatch_jobs WHERE state IN ('PENDING','RETRY') "
                + "AND next_attempt_at <= now() ORDER BY created_at LIMIT 20 FOR UPDATE SKIP LOCKED", (rs, row) ->
                new DispatchJob(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class), rs.getInt("attempt")));
        for (DispatchJob job : jobs) offerNext(job);
    }

    private void offerNext(DispatchJob job) {
        List<Double> restaurant = jdbc.query("SELECT a.latitude, a.longitude FROM orders o "
                + "JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?", (rs, row) -> rs.getDouble(1), job.orderId());
        List<Double> restaurantLng = jdbc.query("SELECT a.longitude FROM orders o JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?",
                (rs, row) -> rs.getDouble(1), job.orderId());
        if (restaurant.isEmpty() || restaurantLng.isEmpty()) {
            retry(job);
            return;
        }
        double lat = restaurant.getFirst();
        double lng = restaurantLng.getFirst();
        List<Candidate> candidates = jdbc.query("SELECT a.id, a.latitude, a.longitude, a.last_seen_at FROM actors a WHERE a.role='RIDER' AND a.enabled "
                + "AND a.last_seen_at >= now() - interval '60 seconds' AND a.active_load < a.capacity "
                + "AND a.latitude IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dispatch_offers o "
                + "WHERE o.order_id=? AND o.rider_id=a.id)",
                (rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getDouble("latitude"),
                        rs.getDouble("longitude"), rs.getTimestamp("last_seen_at").toInstant()), job.orderId());
        Candidate best = candidates.stream().map(candidate -> candidate.withDistance(distanceMeters(lat, lng,
                        candidate.latitude(), candidate.longitude())))
                .filter(candidate -> candidate.distanceMeters() <= radiusMeters)
                .min(Comparator.comparingDouble(Candidate::distanceMeters).thenComparing(Candidate::id)).orElse(null);
        if (best == null) {
            retry(job);
            return;
        }
        Integer ready = jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_jobs WHERE state IN ('PENDING','RETRY','OFFERED')", Integer.class);
        Integer free = jdbc.queryForObject("SELECT COUNT(*) FROM actors WHERE role='RIDER' AND enabled "
                + "AND last_seen_at >= now() - interval '60 seconds' AND active_load < capacity", Integer.class);
        double pressure = (free == null || free == 0) ? Double.POSITIVE_INFINITY : (double) ready / free;
        boolean surge = pressure >= surgeThreshold;
        log.info("Dispatch candidate order={} rider={} distance_m={} local_pressure={} surge={}",
                job.orderId(), best.id(), Math.round(best.distanceMeters()), pressure, surge);
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, rider_id, state, expires_at) VALUES (?, ?, ?, 'PENDING', now() + interval '30 seconds')",
                UUID.randomUUID(), job.orderId(), best.id());
        jdbc.update("UPDATE dispatch_jobs SET state='OFFERED', attempt=attempt+1 WHERE id=?", job.id());
    }

    private void retry(DispatchJob job) {
        jdbc.update("UPDATE dispatch_jobs SET state='RETRY', attempt=attempt+1, next_attempt_at=now() + interval '5 seconds' WHERE id=?", job.id());
    }

    private double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double latDelta = Math.toRadians(lat2 - lat1);
        double lngDelta = Math.toRadians(lng2 - lng1);
        double a = Math.sin(latDelta / 2) * Math.sin(latDelta / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(lngDelta / 2) * Math.sin(lngDelta / 2);
        return 6_371_000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    @Transactional(readOnly = true)
    public RiderLocationDtos.OffersResponse getOffers(UUID riderId) {
        var offers = jdbc.query("SELECT id, order_id FROM dispatch_offers WHERE rider_id=? AND state='PENDING' "
                        + "AND expires_at > now() ORDER BY offered_at",
                (rs, row) -> new RiderLocationDtos.OfferSummary(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class)), riderId);
        return new RiderLocationDtos.OffersResponse(offers);
    }

    @Transactional
    public void accept(UUID riderId, UUID offerId) {
        List<Offer> rows = jdbc.query("SELECT order_id, rider_id FROM dispatch_offers WHERE id=? AND state='PENDING' AND expires_at > now() FOR UPDATE",
                (rs, row) -> mapOffer(rs), offerId);
        if (rows.isEmpty() || !riderId.equals(rows.getFirst().riderId()))
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_AVAILABLE", "Offer is expired or unavailable");
        Offer offer = rows.getFirst();
        int assigned = jdbc.update("UPDATE orders SET assigned_rider_id=?, version=version+1, updated_at=now() WHERE id=? AND status='READY' AND assigned_rider_id IS NULL",
                riderId, offer.orderId());
        int reserved = jdbc.update("UPDATE actors SET active_load=active_load+1 WHERE id=? AND role='RIDER' AND enabled AND active_load < capacity", riderId);
        if (assigned != 1 || reserved != 1)
            throw new ApiException(HttpStatus.CONFLICT, "ASSIGNMENT_UNAVAILABLE", "Order or rider capacity is no longer available");
        jdbc.update("UPDATE dispatch_offers SET state='ACCEPTED', responded_at=now() WHERE id=?", offerId);
        jdbc.update("UPDATE dispatch_jobs SET state='ASSIGNED' WHERE order_id=?", offer.orderId());
    }

    private Offer mapOffer(ResultSet rs) throws SQLException {
        return new Offer(rs.getObject("order_id", UUID.class), rs.getObject("rider_id", UUID.class));
    }
    private record DispatchJob(UUID id, UUID orderId, int attempt) {}
    private record Candidate(UUID id, double latitude, double longitude, java.time.Instant lastSeen, double distanceMeters) {
        Candidate(UUID id, double latitude, double longitude, java.time.Instant lastSeen) {
            this(id, latitude, longitude, lastSeen, Double.MAX_VALUE);
        }
        Candidate withDistance(double distance) { return new Candidate(id, latitude, longitude, lastSeen, distance); }
    }
    private record Offer(UUID orderId, UUID riderId) {}
}
