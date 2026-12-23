package com.tomatolive.location;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.config.LocationProperties;
import com.tomatolive.rider.RiderRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RiderLocationService {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

    public static final String GEO_KEY = "riders:geo";
    public static final String LAST_SEEN_KEY = "riders:last_seen";
    public static final String RIDER_HASH_PREFIX = "rider:loc:";
    public static final String RIDER_KNOWN_PREFIX = "rider:known:";
    public static final String LOCATION_CHANNEL = "tomatolive:rider-locations";

    private static final double MIN_GEO_LAT = -85.05112878;
    private static final double MAX_GEO_LAT = 85.05112878;

    private static final DefaultRedisScript<Long> UPDATE_LOCATION_SCRIPT = new DefaultRedisScript<>(
            """
            local geoKey = KEYS[1]
            local lastSeenKey = KEYS[2]
            local hashKey = KEYS[3]
            local riderId = ARGV[1]
            local lng = ARGV[2]
            local lat = ARGV[3]
            local serverTs = ARGV[4]
            local clientTs = tonumber(ARGV[5])
            local ttlSeconds = tonumber(ARGV[6])

            if clientTs >= 0 then
                local existingClientTs = redis.call('HGET', hashKey, 'client_ts')
                if existingClientTs and tonumber(existingClientTs) > clientTs then
                    return 0
                end
            end

            redis.call('GEOADD', geoKey, lng, lat, riderId)
            redis.call('ZADD', lastSeenKey, serverTs, riderId)
            if clientTs >= 0 then
                redis.call('HSET', hashKey, 'lat', lat, 'lng', lng, 'server_ts', serverTs, 'client_ts', tostring(clientTs))
            else
                redis.call('HSET', hashKey, 'lat', lat, 'lng', lng, 'server_ts', serverTs)
            end
            redis.call('EXPIRE', hashKey, ttlSeconds)
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final RiderRepository riderRepository;
    private final LocationProperties locationProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public RiderLocationService(
            StringRedisTemplate redisTemplate,
            RiderRepository riderRepository,
            LocationProperties locationProperties,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.redisTemplate = redisTemplate;
        this.riderRepository = riderRepository;
        this.locationProperties = locationProperties;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    public RiderLocationResponse ingestLocation(UUID riderId, RiderLocationRequest request) {
        validateCoordinates(request.lat(), request.lng());
        ensureRiderExists(riderId);

        Instant serverNow = clock.instant();
        long serverEpochMs = serverNow.toEpochMilli();
        long clientEpochMs = request.timestamp() != null ? request.timestamp().toEpochMilli() : -1L;

        Long result;
        try {
            result = redisTemplate.execute(
                    UPDATE_LOCATION_SCRIPT,
                    List.of(GEO_KEY, LAST_SEEN_KEY, RIDER_HASH_PREFIX + riderId),
                    riderId.toString(),
                    Double.toString(request.lng()),
                    Double.toString(request.lat()),
                    Long.toString(serverEpochMs),
                    Long.toString(clientEpochMs),
                    Long.toString(locationProperties.hashTtlSeconds())
            );
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "ingest").increment();
            log.warn("Redis unavailable during location ingest for rider={}", riderId, ex);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LOCATION_STORE_UNAVAILABLE",
                    "Rider location store is temporarily unavailable");
        }

        boolean updated = result != null && result == 1L;
        if (!updated) {
            meterRegistry.counter("tomatolive.location.pings.stale").increment();
            Optional<RiderLocationSnapshot> current = getRiderLocation(riderId);
            if (current.isPresent()) {
                RiderLocationSnapshot snap = current.get();
                return new RiderLocationResponse(
                        riderId,
                        snap.lat(),
                        snap.lng(),
                        false,
                        true,
                        snap.online(),
                        snap.serverTimestamp()
                );
            }
            return new RiderLocationResponse(riderId, request.lat(), request.lng(), false, true, false, serverNow);
        }

        meterRegistry.counter("tomatolive.location.pings.accepted").increment();
        publishLocationUpdate(new RiderLocationUpdatedEvent(riderId, request.lat(), request.lng(), serverNow));
        return new RiderLocationResponse(riderId, request.lat(), request.lng(), true, false, true, serverNow);
    }

    public void seedLocation(UUID riderId, double lat, double lng, Instant timestamp) {
        if (!Double.isFinite(lat) || !Double.isFinite(lng) || lat < MIN_GEO_LAT || lat > MAX_GEO_LAT) {
            return;
        }
        long serverEpochMs = timestamp.toEpochMilli();
        try {
            redisTemplate.opsForValue().set(
                    RIDER_KNOWN_PREFIX + riderId,
                    "1",
                    Duration.ofSeconds(locationProperties.hashTtlSeconds())
            );
            redisTemplate.execute(
                    UPDATE_LOCATION_SCRIPT,
                    List.of(GEO_KEY, LAST_SEEN_KEY, RIDER_HASH_PREFIX + riderId),
                    riderId.toString(),
                    Double.toString(lng),
                    Double.toString(lat),
                    Long.toString(serverEpochMs),
                    "-1",
                    Long.toString(locationProperties.hashTtlSeconds())
            );
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "seed").increment();
            log.warn("Failed to seed initial Redis GEO location for rider={}", riderId, ex);
        }
    }

    public Optional<RiderLocationSnapshot> getRiderLocation(UUID riderId) {
        try {
            Map<Object, Object> entries = redisTemplate.opsForHash().entries(RIDER_HASH_PREFIX + riderId);
            if (entries.isEmpty()) {
                return Optional.empty();
            }
            Object latObj = entries.get("lat");
            Object lngObj = entries.get("lng");
            Object serverTsObj = entries.get("server_ts");
            if (latObj == null || lngObj == null || serverTsObj == null) {
                return Optional.empty();
            }
            double lat = Double.parseDouble(latObj.toString());
            double lng = Double.parseDouble(lngObj.toString());
            long serverTs = Long.parseLong(serverTsObj.toString());
            Object clientTsObj = entries.get("client_ts");
            Instant clientInstant = clientTsObj != null
                    ? Instant.ofEpochMilli(Long.parseLong(clientTsObj.toString()))
                    : null;

            long cutoffMs = clock.millis() - (locationProperties.offlineThresholdSeconds() * 1000L);
            boolean online = serverTs > cutoffMs;
            return Optional.of(new RiderLocationSnapshot(
                    riderId,
                    lat,
                    lng,
                    Instant.ofEpochMilli(serverTs),
                    clientInstant,
                    online
            ));
        } catch (DataAccessException | NumberFormatException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "read").increment();
            log.warn("Unable to read Redis location for rider={}", riderId, ex);
            return Optional.empty();
        }
    }

    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusKm, int maxResults) {
        double effectiveRadiusKm = Math.min(Math.max(radiusKm, 0.5), locationProperties.maxSearchRadiusKm());
        int fetchLimit = Math.max(maxResults * 3, 50);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results;
        try {
            RedisGeoCommands.GeoSearchCommandArgs args = RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                    .includeDistance()
                    .includeCoordinates()
                    .sortAscending()
                    .limit(fetchLimit);

            results = redisTemplate.opsForGeo().search(
                    GEO_KEY,
                    GeoReference.fromCoordinate(lng, lat),
                    new Distance(effectiveRadiusKm, Metrics.KILOMETERS),
                    args
            );
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "search").increment();
            log.warn("Redis GEO search failed near ({}, {})", lat, lng, ex);
            return List.of();
        }

        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> candidates = results.getContent();
        Object[] memberKeys = candidates.stream()
                .map(r -> (Object) r.getContent().getName())
                .toArray();

        List<Double> scores;
        try {
            scores = redisTemplate.opsForZSet().score(LAST_SEEN_KEY, memberKeys);
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "zscore").increment();
            log.warn("Redis last_seen lookup failed", ex);
            return List.of();
        }

        long cutoffMs = clock.millis() - (locationProperties.offlineThresholdSeconds() * 1000L);
        List<NearbyRider> onlineRiders = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            GeoResult<RedisGeoCommands.GeoLocation<String>> geoResult = candidates.get(i);
            Double score = (scores != null && i < scores.size()) ? scores.get(i) : null;
            if (score == null || score.longValue() <= cutoffMs) {
                continue;
            }
            String name = geoResult.getContent().getName();
            Point point = geoResult.getContent().getPoint();
            double distanceKm = geoResult.getDistance() != null ? geoResult.getDistance().getValue() : 0.0;
            if (point == null) {
                continue;
            }
            try {
                onlineRiders.add(new NearbyRider(
                        UUID.fromString(name),
                        distanceKm,
                        point.getY(),
                        point.getX(),
                        Instant.ofEpochMilli(score.longValue())
                ));
                if (onlineRiders.size() >= maxResults) {
                    break;
                }
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed member keys if any exist in Redis.
            }
        }
        return onlineRiders;
    }

    @Scheduled(fixedDelayString = "${app.location.eviction-interval-ms:30000}")
    public long evictStaleRiders() {
        long cutoffMs = clock.millis() - (locationProperties.offlineThresholdSeconds() * 1000L);
        try {
            Set<String> staleRiderIds = redisTemplate.opsForZSet()
                    .rangeByScore(LAST_SEEN_KEY, Double.NEGATIVE_INFINITY, cutoffMs);
            if (staleRiderIds == null || staleRiderIds.isEmpty()) {
                return 0L;
            }
            String[] members = staleRiderIds.toArray(String[]::new);
            redisTemplate.opsForGeo().remove(GEO_KEY, members);
            redisTemplate.opsForZSet().remove(LAST_SEEN_KEY, (Object[]) members);
            meterRegistry.counter("tomatolive.location.riders.evicted").increment(members.length);
            return members.length;
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "evict").increment();
            log.warn("Failed to evict stale riders from Redis", ex);
            return 0L;
        }
    }

    private void ensureRiderExists(UUID riderId) {
        String knownKey = RIDER_KNOWN_PREFIX + riderId;
        try {
            if (Boolean.TRUE.equals(redisTemplate.hasKey(knownKey))) {
                return;
            }
        } catch (DataAccessException ex) {
            meterRegistry.counter("tomatolive.location.redis.errors", "op", "known_check").increment();
            log.warn("Redis unavailable checking rider existence cache for rider={}", riderId, ex);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LOCATION_STORE_UNAVAILABLE",
                    "Rider location store is temporarily unavailable");
        }

        if (!riderRepository.existsById(riderId)) {
            throw new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found");
        }

        try {
            redisTemplate.opsForValue().set(
                    knownKey,
                    "1",
                    Duration.ofSeconds(locationProperties.hashTtlSeconds())
            );
        } catch (DataAccessException ex) {
            log.debug("Could not cache known rider marker for rider={}", riderId, ex);
        }
    }

    private void publishLocationUpdate(RiderLocationUpdatedEvent event) {
        eventPublisher.publishEvent(event);
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(LOCATION_CHANNEL, json);
        } catch (DataAccessException | JsonProcessingException ex) {
            log.debug("Non-fatal error publishing location update to Redis Pub/Sub for rider={}", event.riderId(), ex);
        }
    }

    private void validateCoordinates(Double lat, Double lng) {
        if (lat == null || lng == null || !Double.isFinite(lat) || !Double.isFinite(lng)) {
            throw new BadRequestException("INVALID_COORDINATES", "Latitude and longitude must be finite numbers");
        }
        if (lat < MIN_GEO_LAT || lat > MAX_GEO_LAT || lng < -180.0 || lng > 180.0) {
            throw new BadRequestException("INVALID_COORDINATES",
                    "Coordinates outside valid GEO bounds (lat -85.051128..85.051128, lng -180..180)");
        }
    }
}
