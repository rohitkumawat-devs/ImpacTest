package com.impactest.backend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableConfigurationProperties(SandboxExecutionProperties.class)
public class AnalysisExecutorConfig {

    @Bean(name = "analysisTaskExecutor")
    public ThreadPoolTaskExecutor analysisTaskExecutor(
            @Value("${impactest.analysis.executor.core-pool-size:2}") int corePoolSize,
            @Value("${impactest.analysis.executor.max-pool-size:2}") int maxPoolSize,
            @Value("${impactest.analysis.executor.queue-capacity:20}") int queueCapacity) {

        if (corePoolSize < 1) {
            throw new IllegalArgumentException("Analysis executor core pool size must be at least 1.");
        }
        if (maxPoolSize < corePoolSize) {
            throw new IllegalArgumentException(
                    "Analysis executor max pool size must be greater than or equal to core pool size.");
        }
        if (queueCapacity < 0) {
            throw new IllegalArgumentException("Analysis executor queue capacity must not be negative.");
        }

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("impactest-analysis-");
        // Interrupt active workers on shutdown so EngineExecutionService kills child processes cleanly.
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
