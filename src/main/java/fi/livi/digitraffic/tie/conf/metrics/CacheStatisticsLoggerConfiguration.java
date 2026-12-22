package fi.livi.digitraffic.tie.conf.metrics;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import fi.livi.digitraffic.common.annotation.NoJobLogging;
import fi.livi.digitraffic.common.logging.CacheStatisticsLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

@Configuration
public class CacheStatisticsLoggerConfiguration {
    private static final Logger log = LoggerFactory.getLogger(CacheStatisticsLoggerConfiguration.class);
    private final CacheManager cacheManager;
    private final CacheStatisticsLogger statisticsLogger = new CacheStatisticsLogger();

    @Autowired
    public CacheStatisticsLoggerConfiguration(final CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @Scheduled(fixedRate = 60000)
    @NoJobLogging
    void cacheStats() {
        if (cacheManager == null) {
            log.error("method=cacheStats Failed to log cache stats as cacheManager is null");
            return;
        }
        try {
            cacheManager.getCacheNames().forEach(cn -> {
                final CaffeineCache caffeineCache = (CaffeineCache) Objects.requireNonNull(cacheManager.getCache(cn));
                final Cache<Object, Object> nativeCache = caffeineCache.getNativeCache();
                final CacheStats stats =
                    nativeCache instanceof AsyncCache<?,?>
                            ? ((AsyncCache<?,?>) nativeCache).synchronous().stats()
                            : nativeCache.stats();
                statisticsLogger.logCacheStats(cn, stats);
            });
        } catch (final Exception e) {
            log.error("method=cacheStats Failed to log cache stats", e);
        }
    }
}
