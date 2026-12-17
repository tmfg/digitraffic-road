package fi.livi.digitraffic.tie.conf.amazon;

import static org.slf4j.LoggerFactory.getLogger;

import java.util.concurrent.ThreadPoolExecutor;

import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class ThumbnailExecutorConfiguration {

    private static final Logger log = getLogger(ThumbnailExecutorConfiguration.class);

    @Bean
    public ThreadPoolTaskExecutor thumbnailExecutor(
            @Value("${dt.weathercam.thumbnail.queueCapacity:250}") final int queueCapacity) {
        final int cores = Runtime.getRuntime().availableProcessors();
        // Resizing is pure CPU work. Use only half of the cores so that API requests and the
        // ECS health check still get CPU time when many thumbnails are requested at once.
        final int poolSize = Math.max(1, cores / 2);
        final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        // CloudFront waits only 5 seconds for a thumbnail from road web (readTimeout in
        // lambda-weathercam-rewrite) and then sends the request again. A longer queue only
        // produces thumbnails that nobody receives. Excess requests get 429 instead.
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("ThumbnailResizeExecutor-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        log.info(
                "method=thumbnailExecutor Initialized AsyncExecutor with corePoolSize={}, maxPoolSize={}, queueCapacity={}, threadNamePrefix={}",
                executor.getCorePoolSize(),
                executor.getMaxPoolSize(),
                executor.getQueueCapacity(),
                executor.getThreadNamePrefix());
        return executor;
    }
}
