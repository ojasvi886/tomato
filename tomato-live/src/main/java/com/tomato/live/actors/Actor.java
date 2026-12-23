package com.tomato.live.actors;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "actors")
public class Actor {

    public static final String CUSTOMER = "CUSTOMER";
    public static final String RESTAURANT = "RESTAURANT";
    public static final String RIDER = "RIDER";
    public static final String ADMIN = "ADMIN";

    @Id
    private UUID id;

    @Column(nullable = false, length = 20)
    private String role;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_load", nullable = false)
    private int activeLoad;

    private Double latitude;
    private Double longitude;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    protected Actor() {
        // Required by JPA.
    }

    private Actor(String role, int capacity, Double latitude, Double longitude, Instant lastSeenAt) {
        this.id = UUID.randomUUID();
        this.role = role;
        this.capacity = capacity;
        this.latitude = latitude;
        this.longitude = longitude;
        this.lastSeenAt = lastSeenAt;
        this.enabled = true;
        this.activeLoad = 0;
    }

    public static Actor customer() {
        return new Actor(CUSTOMER, 0, null, null, null);
    }

    public static Actor restaurant(double latitude, double longitude) {
        return new Actor(RESTAURANT, 0, latitude, longitude, null);
    }

    public static Actor rider(int capacity, double latitude, double longitude, Instant lastSeenAt) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Rider capacity must be at least one");
        }
        return new Actor(RIDER, capacity, latitude, longitude, lastSeenAt);
    }

    public UUID getId() {
        return id;
    }

    public String getRole() {
        return role;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveLoad() {
        return activeLoad;
    }

    public Double getLatitude() {
        return latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void recordLocation(double latitude, double longitude, Instant seenAt) {
        this.latitude = latitude;
        this.longitude = longitude;
        this.lastSeenAt = seenAt;
    }
}
