package com.tomato.live.location;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.geo.Distance;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Latest rider positions live only in Redis; no ping history is stored. */
@Service
public class LocationService {

    public static final String GEO_KEY = "riders:geo";
    public static final String SEEN_KEY = "riders:lastseen";
    public static final Duration OFFLINE_AFTER = Duration.ofSeconds(60);

    public record Nearby(UUID riderId, double distanceKm) {
    }

    // Lua scripts run atomically, so a ping and the offline sweep cannot interleave.
    private static final RedisScript<Long> PING = new DefaultRedisScript<>("""
            redis.call('GEOADD', KEYS[1], ARGV[1], ARGV[2], ARGV[3])
            redis.call('ZADD', KEYS[2], ARGV[4], ARGV[3])
            return 1
            """, Long.class);

    private static final RedisScript<Long> SWEEP = new DefaultRedisScript<>("""
            local stale = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1], 'LIMIT', 0, 1000)
            for _, id in ipairs(stale) do
              redis.call('ZREM', KEYS[1], id)
              redis.call('ZREM', KEYS[2], id)
            end
            return #stale
            """, Long.class);

    private final StringRedisTemplate redis;

    LocationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void ping(UUID riderId, double lat, double lng) {
        // Redis expects longitude first.
        redis.execute(PING, List.of(GEO_KEY, SEEN_KEY), String.valueOf(lng), String.valueOf(lat),
                riderId.toString(), String.valueOf(System.currentTimeMillis()));
    }

    /** Online riders within the radius, nearest first. */
    public List<Nearby> nearest(double lat, double lng, double radiusKm, int limit) {
        var results = redis.opsForGeo().search(GEO_KEY,
                GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusKm, RedisGeoCommands.DistanceUnit.KILOMETERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                        .includeDistance().sortAscending().limit(limit));
        List<Nearby> nearby = new ArrayList<>();
        if (results == null) {
            return nearby;
        }
        List<String> ids = new ArrayList<>();
        List<Double> distances = new ArrayList<>();
        for (var result : results) {
            ids.add(result.getContent().getName());
            distances.add(result.getDistance().getValue());
        }
        if (ids.isEmpty()) {
            return nearby;
        }
        // One round trip for all last-seen times. Closes the gap between sweeper runs.
        List<Double> seen = redis.opsForZSet().score(SEEN_KEY, ids.toArray());
        long cutoff = cutoff();
        for (int i = 0; i < ids.size(); i++) {
            if (seen.get(i) != null && seen.get(i) > cutoff) {
                nearby.add(new Nearby(UUID.fromString(ids.get(i)), distances.get(i)));
            }
        }
        return nearby;
    }

    public record Coordinates(double lat, double lng) {
    }

    /** Last reported position, empty once the rider is offline. */
    public Optional<Coordinates> position(UUID riderId) {
        Double seen = redis.opsForZSet().score(SEEN_KEY, riderId.toString());
        if (seen == null || seen <= cutoff()) {
            return Optional.empty();
        }
        var points = redis.opsForGeo().position(GEO_KEY, riderId.toString());
        if (points == null || points.isEmpty() || points.getFirst() == null) {
            return Optional.empty();
        }
        return Optional.of(new Coordinates(points.getFirst().getY(), points.getFirst().getX()));
    }

    @Scheduled(fixedDelay = 5000)
    public void removeOfflineRiders() {
        redis.execute(SWEEP, List.of(GEO_KEY, SEEN_KEY), String.valueOf(cutoff()));
    }

    private static long cutoff() {
        return System.currentTimeMillis() - OFFLINE_AFTER.toMillis();
    }
}
