package com.tomato.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomato.live.riders.DispatchService;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.security.jwt-secret=integration-test-jwt-secret-32-bytes-minimum",
        "app.payment.webhook-secret=integration-test-payment-secret",
        "dispatch.worker.enabled=false"
})
class DispatchRaceTests {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired DispatchService dispatch;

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
