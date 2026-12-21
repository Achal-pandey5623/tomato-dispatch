package com.tomato.dispatch.dispatch;

import com.tomato.dispatch.config.TomatoProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DispatchQueue dispatchQueue;
    private final DispatchService dispatchService;
    private final TomatoProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ExecutorService executor;

    public DispatchWorker(DispatchQueue dispatchQueue,
                          DispatchService dispatchService,
                          TomatoProperties properties) {
        this.dispatchQueue = dispatchQueue;
        this.dispatchService = dispatchService;
        this.properties = properties;
    }

    @PostConstruct
    public void start() {
        int threads = Math.max(1, properties.getDispatch().getWorkerThreads());
        running.set(true);
        executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r);
            t.setName("dispatch-worker-" + t.threadId());
            t.setDaemon(true);
            return t;
        });

        for (int i = 0; i < threads; i++) {
            executor.submit(this::runLoop);
        }
        log.info("Started {} async dispatch worker thread(s)", threads);
    }

    private void runLoop() {
        while (running.get()) {
            try {
                Optional<DispatchQueue.DispatchJob> jobOpt = dispatchQueue.poll(Duration.ofMillis(250));
                if (jobOpt.isPresent()) {
                    DispatchQueue.DispatchJob job = jobOpt.get();
                    dispatchService.processDispatchJob(job);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                log.error("Dispatch worker failed processing job: {}", ex.getMessage(), ex);
            }
        }
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
