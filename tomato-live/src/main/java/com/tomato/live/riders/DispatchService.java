package com.tomato.live.riders;

import com.tomato.live.api.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchService {
    private final JdbcTemplate jdbc;
    public DispatchService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Scheduled(fixedDelayString = "${dispatch.poll-interval-ms:1000}")
    @Transactional
    public void dispatchDueJobs() {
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
        List<UUID> riders = jdbc.query("SELECT a.id FROM actors a WHERE a.role='RIDER' AND a.enabled "
                + "AND a.last_seen_at >= now() - interval '60 seconds' AND a.active_load < a.capacity "
                + "AND a.latitude IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dispatch_offers o "
                + "WHERE o.order_id=? AND o.rider_id=a.id) ORDER BY a.last_seen_at DESC, a.id LIMIT 1",
                (rs, row) -> rs.getObject(1, UUID.class), job.orderId());
        if (riders.isEmpty()) {
            jdbc.update("UPDATE dispatch_jobs SET state='RETRY', attempt=attempt+1, next_attempt_at=now() + interval '5 seconds' WHERE id=?", job.id());
            return;
        }
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, rider_id, state, expires_at) VALUES (?, ?, ?, 'PENDING', now() + interval '30 seconds')",
                UUID.randomUUID(), job.orderId(), riders.getFirst());
        jdbc.update("UPDATE dispatch_jobs SET state='OFFERED', attempt=attempt+1 WHERE id=?", job.id());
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
    private record Offer(UUID orderId, UUID riderId) {}
}
