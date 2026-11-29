package com.sameer.sdl.system_design_labs.urlshorter.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

@Service
public class ShortUrlService {

    private static final Logger log = LoggerFactory.getLogger(ShortUrlService.class);
    private static final String COUNTER_KEY = "url:counter";
    private static final String CACHE_KEY_PREFIX = "url:cache:";
    private static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final String BASE62 =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;

    public ShortUrlService(StringRedisTemplate redis, JdbcTemplate jdbc) {
        this.redis = redis;
        this.jdbc = jdbc;
    }

    public String create(String originalUrl, Instant expiresAt) {
        validateOriginalUrl(originalUrl);

        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "expires_at must be in the future");
        }

        Long nextId = redis.opsForValue().increment(COUNTER_KEY);
        if (nextId == null || nextId <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Could not allocate a short code");
        }

        var code = toBase62(nextId);
        log.info("create: Redis allocated ID {}. Base62 short code is {}.", nextId, code);
        int inserted = jdbc.update("""
                INSERT INTO kskdb.short_urls (short_code, original_url, expires_at)
                VALUES (?, ?, ?)
                ON CONFLICT (short_code) DO NOTHING
                """, code, originalUrl,
                expiresAt == null ? null : Timestamp.from(expiresAt));

        if (inserted == 0) {
            log.warn("create: Counter produced an existing short code {}.", code);
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Could not allocate a unique short code");
        }

        log.info("create: Saved short code {} in PostgreSQL.", code);
        return code;
    }

    public String resolve(String code) {
        var cacheKey = CACHE_KEY_PREFIX + code;
        var cachedUrl = redis.opsForValue().get(cacheKey);

        if (cachedUrl != null) {
            log.info("resolve: Cache hit for code {}.", code);
            return cachedUrl;
        }

        log.info("resolve: Cache miss for code {}. Querying PostgreSQL.", code);

        var links = jdbc.query("""
                SELECT original_url, expires_at
                FROM kskdb.short_urls
                WHERE short_code = ?
                """, (rs, rowNum) -> {
            var expiresAt = rs.getTimestamp("expires_at");
            return new ShortLink(
                    rs.getString("original_url"),
                    expiresAt == null ? null : expiresAt.toInstant());
        }, code);

        if (links.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short link not found");
        }

        var link = links.getFirst();
        var ttl = CACHE_TTL;

        if (link.expiresAt() != null) {
            var remaining = Duration.between(Instant.now(), link.expiresAt());

            if (remaining.isZero() || remaining.isNegative()) {
                throw new ResponseStatusException(HttpStatus.GONE, "Short link has expired");
            }

            if (remaining.compareTo(ttl) < 0) {
                ttl = remaining;
            }
        }

        if (ttl.toMillis() > 0) {
            redis.opsForValue().set(cacheKey, link.originalUrl(), ttl);
        }

        return link.originalUrl();
    }

    private static void validateOriginalUrl(String originalUrl) {
        if (originalUrl == null || originalUrl.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "original_url is required");
        }

        URI uri;
        try {
            uri = URI.create(originalUrl);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "original_url must be a valid URL");
        }

        var scheme = uri.getScheme();
        if (uri.getHost() == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "original_url must be an absolute HTTP or HTTPS URL");
        }
    }

    private static String toBase62(long id) {
        var code = new StringBuilder();

        do {
            code.append(BASE62.charAt((int) (id % 62)));
            id /= 62;
        } while (id > 0);

        return code.reverse().toString();
    }

    private record ShortLink(String originalUrl, Instant expiresAt) {}
}
