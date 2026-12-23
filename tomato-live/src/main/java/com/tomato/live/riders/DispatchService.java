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
        List<Location> restaurant = jdbc.query("SELECT a.latitude, a.longitude FROM orders o "
                + "JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?", (rs, row) ->
                new Location(rs.getDouble("latitude"), rs.getDouble("longitude")), job.orderId());
        if (restaurant.isEmpty()) {
            retry(job);
            return;
        }
        double lat = restaurant.getFirst().latitude();
        double lng = restaurant.getFirst().longitude();
        Integer ready = jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_jobs j "
                + "JOIN orders o ON o.id=j.order_id JOIN actors r ON r.id=o.restaurant_id "
                + "WHERE j.state IN ('PENDING','RETRY','OFFERED') AND r.latitude IS NOT NULL "
                + "AND floor(r.latitude * 10)=floor(? * 10) AND floor(r.longitude * 10)=floor(? * 10)",
                Integer.class, lat, lng);
        Integer free = jdbc.queryForObject("SELECT COUNT(*) FROM actors WHERE role='RIDER' AND enabled "
                + "AND last_seen_at >= now() - interval '60 seconds' AND active_load < capacity "
                + "AND floor(latitude * 10)=floor(? * 10) AND floor(longitude * 10)=floor(? * 10)",
                Integer.class, lat, lng);
        double pressure = (free == null || free == 0) ? Double.POSITIVE_INFINITY : (double) ready / free;
        boolean surge = pressure >= surgeThreshold;
        List<Candidate> candidates = jdbc.query("SELECT a.id, a.latitude, a.longitude, a.last_seen_at, "
                + "COALESCE(a.last_assigned_at, a.created_at) AS idle_since FROM actors a WHERE a.role='RIDER' AND a.enabled "
                + "AND a.last_seen_at >= now() - interval '60 seconds' AND a.active_load < a.capacity "
                + "AND a.latitude IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dispatch_offers o "
                + "WHERE o.order_id=? AND o.rider_id=a.id)",
                (rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getDouble("latitude"),
                        rs.getDouble("longitude"), rs.getTimestamp("idle_since").toInstant()), job.orderId());
        Candidate best = candidates.stream().map(candidate -> candidate.withDistance(distanceMeters(lat, lng,
                        candidate.latitude(), candidate.longitude())))
                .filter(candidate -> candidate.distanceMeters() <= radiusMeters)
                .map(candidate -> candidate.withScore(candidate.distanceMeters() * (surge ? 1.25 : 1.0)
                        - Math.min(3600, java.time.Duration.between(candidate.idleSince(), java.time.Instant.now()).toSeconds()) * 0.25))
                .min(Comparator.comparingDouble(Candidate::score).thenComparing(Candidate::id)).orElse(null);
        if (best == null) {
            log.info("No eligible rider order={} radius_m={} reason=no_online_rider_with_capacity", job.orderId(), radiusMeters);
            retry(job);
            return;
        }
        log.info("Dispatch candidate order={} rider={} score={} distance_m={} idle_seconds={} local_pressure={} surge={}",
                job.orderId(), best.id(), Math.round(best.score()), Math.round(best.distanceMeters()),
                java.time.Duration.between(best.idleSince(), java.time.Instant.now()).toSeconds(), pressure, surge);
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, rider_id, state, expires_at) VALUES (?, ?, ?, 'PENDING', now() + interval '30 seconds')",
                UUID.randomUUID(), job.orderId(), best.id());
        jdbc.update("UPDATE dispatch_jobs SET state='OFFERED', attempt=attempt+1 WHERE id=?", job.id());
    }

    private void retry(DispatchJob job) {
        jdbc.update("UPDATE dispatch_jobs SET state='RETRY', attempt=attempt+1, "
                + "next_attempt_at=now() + make_interval(secs => LEAST(60, 5 * power(2, LEAST(attempt, 4)))) "
                + "WHERE id=?", job.id());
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
        int reserved = jdbc.update("UPDATE actors SET active_load=active_load+1, last_assigned_at=now() "
                + "WHERE id=? AND role='RIDER' AND enabled AND active_load < capacity", riderId);
        if (assigned != 1 || reserved != 1)
            throw new ApiException(HttpStatus.CONFLICT, "ASSIGNMENT_UNAVAILABLE", "Order or rider capacity is no longer available");
        jdbc.update("UPDATE dispatch_offers SET state='ACCEPTED', responded_at=now() WHERE id=?", offerId);
        jdbc.update("UPDATE dispatch_jobs SET state='ASSIGNED' WHERE order_id=?", offer.orderId());
    }

    private Offer mapOffer(ResultSet rs) throws SQLException {
        return new Offer(rs.getObject("order_id", UUID.class), rs.getObject("rider_id", UUID.class));
    }
    private record DispatchJob(UUID id, UUID orderId, int attempt) {}
    private record Location(double latitude, double longitude) {}
    private record Candidate(UUID id, double latitude, double longitude, java.time.Instant idleSince,
            double distanceMeters, double score) {
        Candidate(UUID id, double latitude, double longitude, java.time.Instant idleSince) {
            this(id, latitude, longitude, idleSince, Double.MAX_VALUE, Double.MAX_VALUE);
        }
        Candidate withDistance(double distance) { return new Candidate(id, latitude, longitude, idleSince, distance, Double.MAX_VALUE); }
        Candidate withScore(double value) { return new Candidate(id, latitude, longitude, idleSince, distanceMeters, value); }
    }
    private record Offer(UUID orderId, UUID riderId) {}
}
