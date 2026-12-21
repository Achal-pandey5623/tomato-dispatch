package com.tomato.dispatch.dispatch;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DispatchQueueJobRepository extends JpaRepository<DispatchQueueJobEntity, String> {
    List<DispatchQueueJobEntity> findByStatusOrderByCreatedAtAsc(String status);
}
