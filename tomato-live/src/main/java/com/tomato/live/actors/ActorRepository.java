package com.tomato.live.actors;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ActorRepository extends JpaRepository<Actor, UUID> {

    @Query(value = "SELECT id FROM orders WHERE assigned_rider_id = :riderId AND status IN ('READY','PICKED_UP')",
            nativeQuery = true)
    java.util.List<UUID> findAssignedOrderIds(@Param("riderId") UUID riderId);
}
