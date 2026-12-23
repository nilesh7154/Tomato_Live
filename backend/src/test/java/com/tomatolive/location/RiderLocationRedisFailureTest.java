package com.tomatolive.location;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.config.LocationProperties;
import com.tomatolive.rider.RiderRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Distance;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RiderLocationRedisFailureTest {

    @Test
    @SuppressWarnings("unchecked")
    void redisOutageHandledGracefullyWithoutCorruptingDatabaseState() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RiderRepository riderRepository = mock(RiderRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);

        when(redisTemplate.hasKey(anyString()))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        when(geoOps.search(anyString(), any(GeoReference.class), any(Distance.class), any(RedisGeoCommands.GeoSearchCommandArgs.class)))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(hashOps.entries(anyString()))
                .thenThrow(new RedisConnectionFailureException("Redis down"));

        RiderLocationService service = new RiderLocationService(
                redisTemplate,
                riderRepository,
                new LocationProperties(60, 5.0, 15.0, 3600),
                publisher,
                new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC),
                new SimpleMeterRegistry()
        );

        UUID riderId = UUID.randomUUID();
        assertThatThrownBy(() -> service.ingestLocation(riderId, new RiderLocationRequest(19.076, 72.8777, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        List<NearbyRider> nearby = service.findNearbyOnlineRiders(19.076, 72.8777, 5.0, 10);
        Optional<RiderLocationSnapshot> snapshot = service.getRiderLocation(riderId);

        assertThat(nearby).isEmpty();
        assertThat(snapshot).isEmpty();
        verify(riderRepository, never()).save(any());
        verify(publisher, never()).publishEvent(any());
    }
}
