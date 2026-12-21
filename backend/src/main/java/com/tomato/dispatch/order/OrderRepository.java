package com.tomato.dispatch.order;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<OrderEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderEntity o WHERE o.id = :id")
    Optional<OrderEntity> findByIdForUpdate(@Param("id") String id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE OrderEntity o SET o.assignedRiderId = :riderId WHERE o.id = :orderId AND o.assignedRiderId IS NULL AND o.status = :requiredStatus")
    int tryAssignRider(@Param("orderId") String orderId,
                       @Param("riderId") String riderId,
                       @Param("requiredStatus") OrderStatus requiredStatus);

    List<OrderEntity> findByAssignedRiderIdAndStatusIn(String riderId, Collection<OrderStatus> statuses);

    List<OrderEntity> findByStatusIn(Collection<OrderStatus> statuses);

    long countByStatus(OrderStatus status);

    long countByStatusAndAssignedRiderIdIsNull(OrderStatus status);

    List<OrderEntity> findTop100ByOrderByPlacedAtDesc();
}
