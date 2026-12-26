package com.tomato.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomato.live.riders.DispatchService;
import com.tomato.live.orders.OrderService;
import com.tomato.live.orders.FoodOrder;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.security.jwt-secret=integration-test-jwt-secret-32-bytes-minimum",
        "app.payment.webhook-secret=integration-test-payment-secret",
        "dispatch.worker.enabled=true",
        "dispatch.poll-interval-ms=60000",
        "dispatch.geo-rebuild-interval-seconds=0",
        "dispatch.surge-pressure-threshold=0.1"
})
class DispatchRaceTests {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @Container
    static final GenericContainer<?> redisContainer = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redisContainer::getHost);
        registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired DispatchService dispatch;
    @Autowired StringRedisTemplate redis;
    @Autowired OrderService orderService;

    @Test
    void workerReprocessingOutboxDoesNotDuplicateDispatchJobOrOffer() {
        UUID rider = UUID.randomUUID();
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID outbox = UUID.randomUUID();
        insertActor(rider, "RIDER", 1, 0, 12.97, 77.59);
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(order, customer, restaurant);
        jdbc.update("INSERT INTO outbox_events(id,event_type,aggregate_id,payload) VALUES (?, 'OrderReady', ?, '{}'::jsonb)", outbox, order);
        redis.delete("riders:locations");

        dispatch.dispatchDueJobs();

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_jobs WHERE order_id=?", Integer.class, order));
        assertTrue(jdbc.queryForObject("SELECT processed_at IS NOT NULL FROM outbox_events WHERE id=?", Boolean.class, outbox));
        assertTrue(redis.opsForGeo().position("riders:locations", rider.toString()).getFirst() != null);

        // Simulate redelivery after the event's acknowledgement was lost.
        jdbc.update("UPDATE outbox_events SET processed_at=NULL WHERE id=?", outbox);
        dispatch.dispatchDueJobs();

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_jobs WHERE order_id=?", Integer.class, order));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_offers WHERE order_id=?", Integer.class, order));
        assertTrue(jdbc.queryForObject("SELECT processed_at IS NOT NULL FROM outbox_events WHERE id=?", Boolean.class, outbox));
    }

    @Test
    void deliveryBatchCompletesAfterBothOrdersFinishAndCapacityIsReleased() {
        UUID rider = UUID.randomUUID(); UUID restaurant = UUID.randomUUID(); UUID customer = UUID.randomUUID();
        UUID first = UUID.randomUUID(); UUID second = UUID.randomUUID();
        insertActor(rider, "RIDER", 2, 2, 12.97, 77.59);
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(first, customer, restaurant); insertOrder(second, customer, restaurant);
        jdbc.update("UPDATE orders SET assigned_rider_id=? WHERE id IN (?,?)", rider, first, second);
        jdbc.update("INSERT INTO delivery_batches(id,rider_id,first_order_id,second_order_id) VALUES (?,?,?,?)",
                UUID.randomUUID(), rider, first, second);

        orderService.updateStatus(rider, "RIDER", first, FoodOrder.Status.PICKED_UP);
        orderService.updateStatus(rider, "RIDER", first, FoodOrder.Status.DELIVERED);
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT state FROM delivery_batches WHERE first_order_id=?", String.class, first));
        orderService.updateStatus(rider, "RIDER", second, FoodOrder.Status.PICKED_UP);
        orderService.updateStatus(rider, "RIDER", second, FoodOrder.Status.DELIVERED);

        assertEquals("COMPLETED", jdbc.queryForObject("SELECT state FROM delivery_batches WHERE first_order_id=?", String.class, first));
        assertEquals(0, jdbc.queryForObject("SELECT active_load FROM actors WHERE id=?", Integer.class, rider));
    }

    @Test
    void twoOrdersCannotReserveTheRidersLastCapacitySlot() throws Exception {
        UUID rider = UUID.randomUUID();
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID firstOrder = UUID.randomUUID();
        UUID secondOrder = UUID.randomUUID();
        UUID firstOffer = UUID.randomUUID();
        UUID secondOffer = UUID.randomUUID();
        insertActor(rider, "RIDER", 1, 0, 12.97, 77.59);
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(firstOrder, customer, restaurant);
        insertOrder(secondOrder, customer, restaurant);
        insertOffer(firstOffer, firstOrder, rider);
        insertOffer(secondOffer, secondOrder, rider);

        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        var one = pool.submit(() -> acceptWhenStarted(start, rider, firstOffer, accepted));
        var two = pool.submit(() -> acceptWhenStarted(start, rider, secondOffer, accepted));
        start.countDown();
        one.get();
        two.get();
        pool.shutdown();

        assertEquals(1, accepted.get());
        assertEquals(1, jdbc.queryForObject("SELECT active_load FROM actors WHERE id=?", Integer.class, rider));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE assigned_rider_id=?", Integer.class, rider));
    }

    @Test
    void offerTimeoutRacingAcceptanceHasExactlyOneConsistentOutcome() throws Exception {
        UUID rider = UUID.randomUUID();
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID offer = UUID.randomUUID();
        insertActor(rider, "RIDER", 1, 0, 12.97, 77.59);
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(order, customer, restaurant);
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, rider_id, state, expires_at) "
                + "VALUES (?, ?, ?, 'PENDING', now() + interval '150 milliseconds')", offer, order, rider);

        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        var accept = pool.submit(() -> {
            try {
                start.await();
                dispatch.accept(rider, offer);
                result.set("ACCEPTED");
            } catch (RuntimeException exception) {
                result.set("REJECTED");
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        });
        var timeout = pool.submit(() -> {
            try {
                start.await();
                Thread.sleep(150);
                dispatch.expireOffers();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        });
        start.countDown();
        accept.get();
        timeout.get();
        pool.shutdown();

        String state = jdbc.queryForObject("SELECT state FROM dispatch_offers WHERE id=?", String.class, offer);
        int load = jdbc.queryForObject("SELECT active_load FROM actors WHERE id=?", Integer.class, rider);
        UUID assigned = jdbc.queryForObject("SELECT assigned_rider_id FROM orders WHERE id=?", UUID.class, order);
        assertTrue("ACCEPTED".equals(state) || "EXPIRED".equals(state));
        if ("ACCEPTED".equals(state)) {
            assertEquals("ACCEPTED", result.get());
            assertEquals(1, load);
            assertEquals(rider, assigned);
        } else {
            assertEquals(0, load);
            assertEquals(null, assigned);
        }
    }

    @Test
    void dispatchJobRetriesWithBackoffWhenNoRiderIsEligible() {
        jdbc.update("UPDATE actors SET last_seen_at=now()-interval '2 minutes' WHERE role='RIDER'");
        redis.delete("riders:locations");
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(order, customer, restaurant);
        jdbc.update("INSERT INTO dispatch_jobs (id, order_id) VALUES (?, ?)", job, order);

        dispatch.dispatchDueJobs();

        assertEquals("RETRY", jdbc.queryForObject("SELECT state FROM dispatch_jobs WHERE id=?", String.class, job));
        assertEquals(1, jdbc.queryForObject("SELECT attempt FROM dispatch_jobs WHERE id=?", Integer.class, job));
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject("SELECT next_attempt_at > now() FROM dispatch_jobs WHERE id=?",
                Boolean.class, job)));
    }

    @Test
    void expiredOfferCanBeRetriedWithTheSameRider() {
        UUID rider = UUID.randomUUID(); UUID restaurant = UUID.randomUUID(); UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID(); UUID job = UUID.randomUUID();
        insertActor(rider, "RIDER", 1, 0, 41.0, 101.0);
        insertActor(restaurant, "RESTAURANT", 0, 0, 41.0, 101.0);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(order, customer, restaurant);
        jdbc.update("INSERT INTO dispatch_jobs (id,order_id,state,next_attempt_at) VALUES (?,?,'RETRY',now()-interval '1 minute')", job, order);
        jdbc.update("INSERT INTO dispatch_offers (id,order_id,rider_id,state,expires_at) VALUES (?, ?, ?, 'PENDING', now()-interval '1 minute')",
                UUID.randomUUID(), order, rider);

        dispatch.dispatchDueJobs();

        assertEquals(1, jdbc.queryForObject("SELECT attempt FROM dispatch_jobs WHERE id=?", Integer.class, job));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_offers WHERE order_id=? AND rider_id=?",
                Integer.class, order, rider));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_offers WHERE order_id=? AND rider_id=? AND state='PENDING'",
                Integer.class, order, rider));
    }

    @Test
    void ordersOutsideTheTenMinuteWindowAreNotBatched() {
        UUID rider = UUID.randomUUID(); UUID restaurant = UUID.randomUUID(); UUID customer = UUID.randomUUID();
        UUID first = UUID.randomUUID(); UUID second = UUID.randomUUID();
        insertActor(rider, "RIDER", 2, 0, 12.97, 77.59);
        insertActor(restaurant, "RESTAURANT", 0, 0, 12.97, 77.59);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        insertOrder(first, customer, restaurant); insertOrder(second, customer, restaurant);
        jdbc.update("UPDATE orders SET delivery_latitude=12.98,delivery_longitude=77.60 WHERE id IN (?,?)", first, second);
        jdbc.update("UPDATE orders SET created_at=now()-interval '11 minutes' WHERE id=?", first);
        jdbc.update("INSERT INTO dispatch_jobs(id,order_id) VALUES (?,?),(?,?)",
                UUID.randomUUID(), first, UUID.randomUUID(), second);

        dispatch.dispatchDueJobs();

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_offers WHERE order_id IN (?,?) AND second_order_id IS NOT NULL",
                Integer.class, first, second));
    }

    @Test
    void equalSurgeScoresUseRiderUuidAsStableTieBreak() {
        UUID lowerRider = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID higherRider = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        insertActor(lowerRider, "RIDER", 1, 0, 20.0, 20.0);
        insertActor(higherRider, "RIDER", 1, 0, 20.0, 20.0);
        insertActor(restaurant, "RESTAURANT", 0, 0, 20.0, 20.0);
        insertActor(customer, "CUSTOMER", 0, 0, null, null);
        jdbc.update("UPDATE actors SET last_assigned_at=now()-interval '1 hour' WHERE id IN (?,?)",
                lowerRider, higherRider);
        insertOrder(order, customer, restaurant);
        jdbc.update("INSERT INTO dispatch_jobs (id, order_id) VALUES (?, ?)", job, order);

        dispatch.dispatchDueJobs();

        UUID offeredRider = jdbc.queryForObject("SELECT rider_id FROM dispatch_offers WHERE order_id=?", UUID.class, order);
        assertEquals(lowerRider, offeredRider);
    }

    private void acceptWhenStarted(CountDownLatch start, UUID rider, UUID offer, AtomicInteger accepted) {
        try {
            start.await();
            dispatch.accept(rider, offer);
            accepted.incrementAndGet();
        } catch (RuntimeException exception) {
            assertTrue(exception.getMessage() != null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private void insertActor(UUID id, String role, int capacity, int load, Double lat, Double lng) {
        jdbc.update("INSERT INTO actors (id, role, enabled, capacity, active_load, latitude, longitude, last_seen_at) "
                + "VALUES (?, ?, true, ?, ?, ?, ?, now())", id, role, capacity, load, lat, lng);
    }

    private void insertOrder(UUID id, UUID customer, UUID restaurant) {
        jdbc.update("INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, total) "
                + "VALUES (?, ?, ?, 'READY', 'SUCCEEDED', 1000)", id, customer, restaurant);
    }

    private void insertOffer(UUID id, UUID order, UUID rider) {
        jdbc.update("INSERT INTO dispatch_offers (id, order_id, rider_id, state, expires_at) "
                + "VALUES (?, ?, ?, 'PENDING', now() + interval '30 seconds')", id, order, rider);
    }
}
