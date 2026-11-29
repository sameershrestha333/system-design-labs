package com.sameer.sdl.system_design_labs.redis.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

@Configuration
public class RedisCacheConfig {

    @Bean
    RedisCacheManager cacheManager(
            RedisConnectionFactory connectionFactory,
            @Value("${spring.cache.redis.time-to-live}") Duration ttl
    ) {
        // Lock while loading: one request fetches the missing product from PostgreSQL while the others wait.
        var writer = RedisCacheWriter.lockingRedisCacheWriter(connectionFactory);

        // Spread out expirations by adding or subtracting up to five seconds from the base TTL.
        var defaults = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl((key, value) -> {
                    var jitterSeconds = ThreadLocalRandom.current().nextInt(-5, 6);
                    return ttl.plusSeconds(jitterSeconds);
                });

        return RedisCacheManager.builder(writer)
                .cacheDefaults(defaults)
                .build();
    }
}
