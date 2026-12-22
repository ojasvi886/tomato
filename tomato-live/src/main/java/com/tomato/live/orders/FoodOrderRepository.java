package com.tomato.live.orders;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FoodOrderRepository extends JpaRepository<FoodOrder, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select order from FoodOrder order where order.id = :id")
    Optional<FoodOrder> findByIdForUpdate(@Param("id") UUID id);
}
