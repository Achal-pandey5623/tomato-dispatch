package com.tomato.dispatch.order;

import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyRepository extends JpaRepository<IdempotencyRecord, IdempotencyRecord.IdempotencyKeyId> {
}
