package com.tomato.dispatch.dispatch;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public interface DispatchQueue {

    record DispatchJob(String jobId, String orderId, int attempt, Instant enqueuedAt) {}

    void enqueue(DispatchJob job);

    Optional<DispatchJob> poll(Duration timeout) throws InterruptedException;

    int size();
}
