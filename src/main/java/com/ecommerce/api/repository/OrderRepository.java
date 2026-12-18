package com.ecommerce.api.repository;

import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.OrderStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {

    List<Order> findByUserIdOrderByCreatedAtDesc(Long userId);

    @EntityGraph(attributePaths = {"items", "items.product"})
    Optional<Order> findWithItemsById(Long id);

    @Query("SELECT o.status FROM Order o WHERE o.id = :orderId")
    Optional<OrderStatus> findStatusById(@Param("orderId") Long orderId);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Order o
            SET o.status = :targetStatus
            WHERE o.id = :orderId
              AND o.status <> :targetStatus
              AND o.status <> :blockedStatus
            """)
    int transitionStatus(
            @Param("orderId") Long orderId,
            @Param("targetStatus") OrderStatus targetStatus,
            @Param("blockedStatus") OrderStatus blockedStatus
    );
}
