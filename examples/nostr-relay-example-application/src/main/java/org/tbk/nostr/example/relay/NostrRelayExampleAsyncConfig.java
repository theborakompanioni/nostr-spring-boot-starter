package org.tbk.nostr.example.relay;

import jakarta.persistence.EntityManagerFactory;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Slf4j
@EnableAsync
@Configuration
@RequiredArgsConstructor
class NostrRelayExampleAsyncConfig implements AsyncConfigurer {

    @NonNull
    private final NostrRelayExampleApplicationProperties properties;

    @Override
    public Executor getAsyncExecutor() {
        return asyncThreadPoolTaskExecutor();
    }

    @Bean
    ThreadPoolTaskExecutor asyncThreadPoolTaskExecutor() {
        ThreadPoolTaskExecutor threadPoolTaskExecutor = new ThreadPoolTaskExecutor();
        threadPoolTaskExecutor.setThreadNamePrefix("tbk-async-");
        threadPoolTaskExecutor.setCorePoolSize(1);
        threadPoolTaskExecutor.setMaxPoolSize(properties.getAsyncExecutor().getMaxPoolSize());
        // a bounded queue: an unbounded queue grows without limit if tasks are submitted faster than they complete
        // (and the pool would never grow beyond its core size). If the queue is full, the submitting thread runs
        // the task itself, which slows down producers instead of rejecting (and failing) the task.
        threadPoolTaskExecutor.setQueueCapacity(properties.getAsyncExecutor().getQueueCapacity());
        threadPoolTaskExecutor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        threadPoolTaskExecutor.setDaemon(false);
        threadPoolTaskExecutor.setWaitForTasksToCompleteOnShutdown(true);
        threadPoolTaskExecutor.setAwaitTerminationSeconds((int) Duration.ofMinutes(2).toSeconds());

        return threadPoolTaskExecutor;
    }

    /**
     * Async tasks that were submitted often need a database connection.
     * This bean should ensure that the entity manager factory is closed after the task executors shuts down.
     */
    @Bean
    DisposableBean gracefulAsyncTaskExecutorShutdown(ThreadPoolTaskExecutor asyncThreadPoolTaskExecutor,
                                                     EntityManagerFactory entityManagerFactory) {
        return () -> {
            log.info("Commencing graceful async task executor shutdown. Waiting for {} active async tasks to complete. {} tasks queued.",
                    asyncThreadPoolTaskExecutor.getActiveCount(),
                    asyncThreadPoolTaskExecutor.getQueueSize());

            if (!entityManagerFactory.isOpen()) {
                log.warn("Shutting down async task executor, but entity manager factory already closed. " +
                         "Already queued tasks that need database access will fail. ");
            }

            asyncThreadPoolTaskExecutor.shutdown();

            log.info("Graceful async task executor shutdown complete.");
        };
    }
}
