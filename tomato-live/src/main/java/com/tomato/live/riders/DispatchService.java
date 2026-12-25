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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;

@Service
public class DispatchService {
    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private final JdbcTemplate jdbc;
    private final boolean workerEnabled;
    private final double radiusMeters;
    private final double surgeThreshold;
    private final double surgeWeight;
    private final long geoRebuildIntervalSeconds;
    private final StringRedisTemplate redis;
    private volatile java.time.Instant lastGeoRebuild = java.time.Instant.MIN;
    public DispatchService(JdbcTemplate jdbc, StringRedisTemplate redis, @Value("${dispatch.worker.enabled:false}") boolean workerEnabled,
            @Value("${dispatch.radius-meters:5000}") double radiusMeters,
            @Value("${dispatch.surge-pressure-threshold:2.0}") double surgeThreshold,
            @Value("${dispatch.surge-weight:1.25}") double surgeWeight,
            @Value("${dispatch.geo-rebuild-interval-seconds:60}") long geoRebuildIntervalSeconds) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.workerEnabled = workerEnabled;
        this.radiusMeters = radiusMeters;
        this.surgeThreshold = surgeThreshold;
        this.surgeWeight = surgeWeight;
        this.geoRebuildIntervalSeconds = geoRebuildIntervalSeconds;
    }

    @Scheduled(fixedDelayString = "${dispatch.poll-interval-ms:1000}")
    @Transactional
    public void dispatchDueJobs() {
        if (!workerEnabled) return;
        expireOffers();
        if (geoRebuildIntervalSeconds <= 0 || lastGeoRebuild.equals(java.time.Instant.MIN)
                || java.time.Duration.between(lastGeoRebuild, java.time.Instant.now()).toSeconds() >= geoRebuildIntervalSeconds) {
            rebuildFreshGeoIndex();
            lastGeoRebuild = java.time.Instant.now();
        }
        processOutbox();
        List<DispatchJob> jobs = jdbc.query("SELECT id, order_id, attempt FROM dispatch_jobs WHERE state IN ('PENDING','RETRY') "
                + "AND next_attempt_at <= now() ORDER BY created_at LIMIT 20 FOR UPDATE SKIP LOCKED", (rs, row) ->
                new DispatchJob(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class), rs.getInt("attempt")));
        for (DispatchJob job : jobs) offerNext(job);
    }

    private void processOutbox() {
        List<OutboxEvent> events = jdbc.query("SELECT id,event_type,aggregate_id FROM outbox_events "
                        + "WHERE processed_at IS NULL ORDER BY created_at LIMIT 100 FOR UPDATE SKIP LOCKED",
                (rs, row) -> new OutboxEvent(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getObject("aggregate_id", UUID.class)));
        for (OutboxEvent event : events) {
            if ("OrderReady".equals(event.type())) {
                jdbc.update("INSERT INTO dispatch_jobs(id,order_id) VALUES (?,?) ON CONFLICT(order_id) DO NOTHING",
                        UUID.randomUUID(), event.aggregateId());
            } else if (!"OrderAccepted".equals(event.type())) {
                log.warn("Ignoring unsupported outbox event id={} type={}", event.id(), event.type());
                continue;
            }
            jdbc.update("UPDATE outbox_events SET processed_at=now() WHERE id=? AND processed_at IS NULL", event.id());
        }
    }

    @Transactional
    public void expireOffers() {
        jdbc.update("UPDATE dispatch_offers SET state='EXPIRED', responded_at=now() WHERE state='PENDING' AND expires_at <= now()");
        jdbc.update("UPDATE dispatch_jobs j SET state='RETRY', next_attempt_at=now() "
                + "WHERE j.state='OFFERED' AND EXISTS (SELECT 1 FROM dispatch_offers o "
                + "WHERE (o.order_id=j.order_id OR o.second_order_id=j.order_id) AND o.state='EXPIRED') AND NOT EXISTS "
                + "(SELECT 1 FROM dispatch_offers p WHERE (p.order_id=j.order_id OR p.second_order_id=j.order_id) AND p.state='PENDING')");
    }

    private void offerNext(DispatchJob job) {
        String currentState = jdbc.queryForObject("SELECT state FROM dispatch_jobs WHERE id=?", String.class, job.id());
        if (!"PENDING".equals(currentState) && !"RETRY".equals(currentState)) return;
        List<Location> restaurant = jdbc.query("SELECT a.latitude, a.longitude FROM orders o "
                + "JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?", (rs, row) ->
                new Location(rs.getDouble("latitude"), rs.getDouble("longitude")), job.orderId());
        if (restaurant.isEmpty()) {
            retry(job);
            return;
        }
        double lat = restaurant.getFirst().latitude();
        double lng = restaurant.getFirst().longitude();
        List<BatchOrder> batchMatches = jdbc.query("SELECT j.id AS job_id, o.id AS order_id FROM orders o "
                + "JOIN dispatch_jobs j ON j.order_id=o.id JOIN orders first_order ON first_order.id=? "
                + "WHERE o.id<>first_order.id AND j.state IN ('PENDING','RETRY') AND o.status='READY' "
                + "AND o.assigned_rider_id IS NULL AND o.restaurant_id=first_order.restaurant_id "
                + "AND abs(extract(epoch FROM (o.created_at-first_order.created_at))) <= 600 "
                + "AND o.delivery_latitude IS NOT NULL AND first_order.delivery_latitude IS NOT NULL "
                + "AND (6371000 * 2 * asin(sqrt(power(sin(radians(o.delivery_latitude-first_order.delivery_latitude)/2),2) "
                + "+ cos(radians(first_order.delivery_latitude))*cos(radians(o.delivery_latitude)) "
                + "* power(sin(radians(o.delivery_longitude-first_order.delivery_longitude)/2),2)))) <= 2000 "
                + "ORDER BY j.created_at LIMIT 1 FOR UPDATE OF j SKIP LOCKED", (rs, row) ->
                new BatchOrder(rs.getObject("job_id", UUID.class), rs.getObject("order_id", UUID.class)), job.orderId());
        BatchOrder batch = batchMatches.isEmpty() ? null : batchMatches.getFirst();
        int orderCount = batch == null ? 1 : 2;
        Integer ready = jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_jobs j "
                + "JOIN orders o ON o.id=j.order_id JOIN actors r ON r.id=o.restaurant_id "
                + "WHERE j.state IN ('PENDING','RETRY','OFFERED') AND r.latitude IS NOT NULL "
                + "AND floor(r.latitude * 10)=floor(? * 10) AND floor(r.longitude * 10)=floor(? * 10)",
                Integer.class, lat, lng);
        Integer free = jdbc.queryForObject("SELECT COUNT(*) FROM actors WHERE role='RIDER' AND enabled "
                + "AND last_seen_at >= now() - interval '60 seconds' AND active_load + ? <= capacity "
                + "AND floor(latitude * 10)=floor(? * 10) AND floor(longitude * 10)=floor(? * 10)",
                Integer.class, orderCount, lat, lng);
        double pressure = (free == null || free == 0) ? Double.POSITIVE_INFINITY : (double) ready / free;
        boolean surge = pressure >= surgeThreshold;
        Candidate best = chooseCandidate(job.orderId(), lat, lng, orderCount, surge);
        if (best == null && batch != null) {
            batch = null;
            orderCount = 1;
            best = chooseCandidate(job.orderId(), lat, lng, orderCount, surge);
        }
        if (best == null) {
            log.info("No eligible rider order={} radius_m={} reason=no_online_rider_with_capacity", job.orderId(), radiusMeters);
            retry(job);
            return;
        }
        log.info("Dispatch candidate order={} rider={} score={} distance_m={} idle_seconds={} local_pressure={} surge={}",
                job.orderId(), best.id(), Math.round(best.score()), Math.round(best.distanceMeters()),
                java.time.Duration.between(best.idleSince(), java.time.Instant.now()).toSeconds(), pressure, surge);
        UUID primaryOrder = job.orderId();
        UUID secondOrder = batch == null ? null : batch.orderId();
        if (secondOrder != null && distanceMeters(lat, lng,
                findDropoffLat(secondOrder), findDropoffLng(secondOrder))
                < distanceMeters(lat, lng, findDropoffLat(primaryOrder), findDropoffLng(primaryOrder))) {
            UUID swap = primaryOrder; primaryOrder = secondOrder; secondOrder = swap;
        }
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, second_order_id, rider_id, state, expires_at) "
                        + "VALUES (?, ?, ?, ?, 'PENDING', now() + interval '30 seconds')",
                UUID.randomUUID(), primaryOrder, secondOrder, best.id());
        jdbc.update("UPDATE dispatch_jobs SET state='OFFERED', attempt=attempt+1 WHERE id=?", job.id());
        if (batch != null) jdbc.update("UPDATE dispatch_jobs SET state='OFFERED', attempt=attempt+1 WHERE id=?", batch.jobId());
    }

    private Candidate chooseCandidate(UUID orderId, double lat, double lng, int orderCount, boolean surge) {
        var nearby = redis.opsForGeo().radius("riders:locations",
                new Circle(new Point(lng, lat), new Distance(radiusMeters / 1000.0, Metrics.KILOMETERS)));
        if (nearby == null || nearby.getContent().isEmpty()) return null;
        List<String> ids = nearby.getContent().stream().map(result -> result.getContent().getName()).toList();
        String marks = String.join(",", java.util.Collections.nCopies(ids.size(), "?::uuid"));
        List<Candidate> candidates = jdbc.query("SELECT a.id, a.latitude, a.longitude, "
                + "COALESCE(a.last_assigned_at, a.created_at) AS idle_since FROM actors a "
                + "WHERE a.role='RIDER' AND a.enabled AND a.last_seen_at >= now() - interval '60 seconds' "
                + "AND a.active_load + ? <= a.capacity AND a.latitude IS NOT NULL AND a.id IN (" + marks + ") "
                + "AND NOT EXISTS (SELECT 1 FROM dispatch_offers o WHERE (o.order_id=?::uuid OR o.second_order_id=?::uuid) "
                + "AND o.rider_id=a.id AND o.state='PENDING' AND o.expires_at > now())",
                (rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getDouble("latitude"),
                        rs.getDouble("longitude"), rs.getTimestamp("idle_since").toInstant()),
                candidateArgs(orderCount, ids, orderId));
        return candidates.stream().map(candidate -> candidate.withDistance(distanceMeters(lat, lng,
                        candidate.latitude(), candidate.longitude())))
                .filter(candidate -> candidate.distanceMeters() <= radiusMeters)
                .map(candidate -> candidate.withScore(candidate.distanceMeters() * (surge ? surgeWeight : 1.0)
                        - Math.min(3600, java.time.Duration.between(candidate.idleSince(), java.time.Instant.now()).toSeconds()) * 0.25))
                .min(Comparator.comparingDouble(Candidate::score).thenComparing(Candidate::id)).orElse(null);
    }

    private Object[] candidateArgs(int count, List<String> ids, UUID orderId) {
        var args = new java.util.ArrayList<Object>(); args.add(count); args.addAll(ids); args.add(orderId); args.add(orderId);
        return args.toArray();
    }

    private double findDropoffLat(UUID orderId) {
        Double value = jdbc.queryForObject("SELECT COALESCE(delivery_latitude, a.latitude) FROM orders o JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?", Double.class, orderId);
        return value == null ? 0 : value;
    }
    private double findDropoffLng(UUID orderId) {
        Double value = jdbc.queryForObject("SELECT COALESCE(delivery_longitude, a.longitude) FROM orders o JOIN actors a ON a.id=o.restaurant_id WHERE o.id=?", Double.class, orderId);
        return value == null ? 0 : value;
    }

    private void rebuildFreshGeoIndex() {
        List<String> stale = jdbc.query("SELECT id::text FROM actors WHERE role='RIDER' AND (last_seen_at IS NULL OR last_seen_at < now() - interval '60 seconds')",
                (rs, row) -> rs.getString(1));
        if (!stale.isEmpty()) redis.opsForGeo().remove("riders:locations", stale.toArray(String[]::new));
        List<GeoActor> fresh = jdbc.query("SELECT id::text,longitude,latitude FROM actors WHERE role='RIDER' "
                        + "AND enabled AND last_seen_at >= now() - interval '60 seconds' AND latitude IS NOT NULL AND longitude IS NOT NULL",
                (rs, row) -> new GeoActor(rs.getString(1), rs.getDouble(2), rs.getDouble(3)));
        for (GeoActor rider : fresh) redis.opsForGeo().add("riders:locations", new Point(rider.longitude(), rider.latitude()), rider.id());
    }

    private void retry(DispatchJob job) {
        jdbc.update("INSERT INTO order_events(order_id,event_type,payload) VALUES (?, 'delay', '{\"category\":\"DISPATCH_WAITING\",\"reason\":\"No eligible online rider with capacity\"}'::jsonb)",
                job.orderId());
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
        var offers = jdbc.query("SELECT id, order_id, second_order_id FROM dispatch_offers WHERE rider_id=? AND state='PENDING' "
                        + "AND expires_at > now() ORDER BY offered_at",
                (rs, row) -> new RiderLocationDtos.OfferSummary(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("second_order_id", UUID.class)), riderId);
        return new RiderLocationDtos.OffersResponse(offers);
    }

    @Transactional
    public void accept(UUID riderId, UUID offerId) {
        List<Offer> rows = jdbc.query("SELECT order_id, second_order_id, rider_id FROM dispatch_offers WHERE id=? AND state='PENDING' AND expires_at > now() FOR UPDATE",
                (rs, row) -> mapOffer(rs), offerId);
        if (rows.isEmpty() || !riderId.equals(rows.getFirst().riderId()))
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_AVAILABLE", "Offer is expired or unavailable");
        Offer offer = rows.getFirst();
        int assigned = jdbc.update("UPDATE orders SET assigned_rider_id=?, version=version+1, updated_at=now() WHERE id=? AND status='READY' AND assigned_rider_id IS NULL",
                riderId, offer.orderId());
        int orderCount = offer.secondOrderId() == null ? 1 : 2;
        int secondAssigned = offer.secondOrderId() == null ? 1 : jdbc.update("UPDATE orders SET assigned_rider_id=?, version=version+1, updated_at=now() "
                + "WHERE id=? AND status='READY' AND assigned_rider_id IS NULL", riderId, offer.secondOrderId());
        int reserved = jdbc.update("UPDATE actors SET active_load=active_load+?, last_assigned_at=now() "
                + "WHERE id=? AND role='RIDER' AND enabled AND active_load + ? <= capacity", orderCount, riderId, orderCount);
        if (assigned != 1 || secondAssigned != 1 || reserved != 1)
            throw new ApiException(HttpStatus.CONFLICT, "ASSIGNMENT_UNAVAILABLE", "Order or rider capacity is no longer available");
        jdbc.update("UPDATE dispatch_offers SET state='ACCEPTED', responded_at=now() WHERE id=?", offerId);
        jdbc.update("UPDATE dispatch_jobs SET state='ASSIGNED' WHERE order_id=?", offer.orderId());
        if (offer.secondOrderId() != null) {
            jdbc.update("UPDATE dispatch_jobs SET state='ASSIGNED' WHERE order_id=?", offer.secondOrderId());
            jdbc.update("INSERT INTO delivery_batches(id,rider_id,first_order_id,second_order_id) VALUES (?,?,?,?)",
                    UUID.randomUUID(), riderId, offer.orderId(), offer.secondOrderId());
        }
    }

    private Offer mapOffer(ResultSet rs) throws SQLException {
        return new Offer(rs.getObject("order_id", UUID.class), rs.getObject("second_order_id", UUID.class),
                rs.getObject("rider_id", UUID.class));
    }
    private record DispatchJob(UUID id, UUID orderId, int attempt) {}
    private record OutboxEvent(UUID id, String type, UUID aggregateId) {}
    private record GeoActor(String id, double longitude, double latitude) {}
    private record BatchOrder(UUID jobId, UUID orderId) {}
    private record Location(double latitude, double longitude) {}
    private record Candidate(UUID id, double latitude, double longitude, java.time.Instant idleSince,
            double distanceMeters, double score) {
        Candidate(UUID id, double latitude, double longitude, java.time.Instant idleSince) {
            this(id, latitude, longitude, idleSince, Double.MAX_VALUE, Double.MAX_VALUE);
        }
        Candidate withDistance(double distance) { return new Candidate(id, latitude, longitude, idleSince, distance, Double.MAX_VALUE); }
        Candidate withScore(double value) { return new Candidate(id, latitude, longitude, idleSince, distanceMeters, value); }
    }
    private record Offer(UUID orderId, UUID secondOrderId, UUID riderId) {}
}
