package com.tomato.dispatch.order;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderEventRepository extends JpaRepository<OrderEventEntity, String> {
    List<OrderEventEntity> findByOrderIdOrderByCreatedAtAsc(String orderId);
}
