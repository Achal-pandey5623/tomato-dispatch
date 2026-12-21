package com.tomato.dispatch.dispatch;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "tomato.dispatch.redis-enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryDispatchQueue implements DispatchQueue {

    private final LinkedBlockingQueue<DispatchJob> queue = new LinkedBlockingQueue<>();

    @Override
    public void enqueue(DispatchJob job) {
        queue.offer(job);
    }

    @Override
    public Optional<DispatchJob> poll(Duration timeout) throws InterruptedException {
        return Optional.ofNullable(queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS));
    }

    @Override
    public int size() {
        return queue.size();
    }
}
