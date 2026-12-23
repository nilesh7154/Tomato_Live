package com.tomatolive.location;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.support.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RecordApplicationEvents
class RiderLocationIntegrationTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MutableClockConfig {
        private static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.parse("2026-12-23T10:00:00Z"));

        static void setNow(Instant instant) {
            NOW.set(instant);
        }

        @Bean
        @Primary
        Clock testClock() {
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return NOW.get();
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RiderLocationService locationService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEvents applicationEvents;

    @BeforeEach
    void resetRedisAndClock() {
        MutableClockConfig.setNow(Instant.parse("2026-12-23T10:00:00Z"));
        redisTemplate.delete(List.of(RiderLocationService.GEO_KEY, RiderLocationService.LAST_SEEN_KEY));
    }

    private JsonNode registerRider(String suffix) throws Exception {
        String body = """
                {
                  "email": "loc-rider-%s@test.local",
                  "password": "Password123!",
                  "fullName": "Location Rider %s",
                  "role": "RIDER",
                  "capacity": 2
                }
                """.formatted(suffix, suffix);

        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    @Test
    void validLocationStoredInRedisWithoutDbWritesAndPublishesEvent() throws Exception {
        JsonNode rider = registerRider(UUID.randomUUID().toString());
        String riderId = rider.get("actorId").asText();
        String riderToken = rider.get("token").asText();

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "lat": 19.0760,
                                  "lng": 72.8777,
                                  "timestamp": "2026-12-23T09:59:58Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rider_id").value(riderId))
                .andExpect(jsonPath("$.lat").value(19.0760))
                .andExpect(jsonPath("$.lng").value(72.8777))
                .andExpect(jsonPath("$.updated").value(true))
                .andExpect(jsonPath("$.stale").value(false))
                .andExpect(jsonPath("$.online").value(true))
                .andExpect(jsonPath("$.timestamp").value("2026-12-23T10:00:00Z"));

        // Verify PostgreSQL riders row was NOT updated by location pings
        Double dbLat = jdbcTemplate.queryForObject(
                "SELECT last_known_lat FROM riders WHERE id = ?", Double.class, UUID.fromString(riderId));
        assertThat(dbLat).isNull();

        // Verify tracking event was published
        long publishedCount = applicationEvents.stream(RiderLocationUpdatedEvent.class)
                .filter(e -> e.riderId().toString().equals(riderId))
                .count();
        assertThat(publishedCount).isEqualTo(1);

        // Older client timestamp must not overwrite newer location
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "lat": 19.1111,
                                  "lng": 72.9999,
                                  "timestamp": "2026-12-23T09:59:50Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(false))
                .andExpect(jsonPath("$.stale").value(true))
                .andExpect(jsonPath("$.lat").value(19.0760))
                .andExpect(jsonPath("$.lng").value(72.8777));
    }

    @Test
    void invalidCoordinatesAndUnauthorizedRiderAccessRejected() throws Exception {
        JsonNode rider1 = registerRider(UUID.randomUUID().toString());
        JsonNode rider2 = registerRider(UUID.randomUUID().toString());
        String rider1Id = rider1.get("actorId").asText();
        String rider1Token = rider1.get("token").asText();
        String rider2Token = rider2.get("token").asText();

        // Another rider cannot update rider1's location
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header("Authorization", "Bearer " + rider2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 19.0760, "lng": 72.8777 }
                                """))
                .andExpect(status().isForbidden());

        // Invalid lat (> 90)
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header("Authorization", "Bearer " + rider1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 91.5, "lng": 72.8777 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Invalid polar Mercator lat (> 85.051128)
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header("Authorization", "Bearer " + rider1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 89.0, "lng": 72.8777 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_COORDINATES"));

        // Invalid lng (< -180)
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header("Authorization", "Bearer " + rider1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 19.0760, "lng": -181.0 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void nearestOnlineRiderOrderingAndOfflineAfter60Seconds() throws Exception {
        JsonNode nearRider = registerRider(UUID.randomUUID().toString());
        JsonNode farRider = registerRider(UUID.randomUUID().toString());
        UUID nearId = UUID.fromString(nearRider.get("actorId").asText());
        UUID farId = UUID.fromString(farRider.get("actorId").asText());

        // Near rider pings ~0.2km away from (19.0760, 72.8777) at T=0
        mockMvc.perform(post("/api/riders/" + nearId + "/location")
                        .header("Authorization", "Bearer " + nearRider.get("token").asText())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 19.0778, "lng": 72.8777 }
                                """))
                .andExpect(status().isOk());

        // Far rider pings ~2.2km away at T=10s
        MutableClockConfig.setNow(Instant.parse("2026-12-23T10:00:10Z"));
        mockMvc.perform(post("/api/riders/" + farId + "/location")
                        .header("Authorization", "Bearer " + farRider.get("token").asText())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "lat": 19.0960, "lng": 72.8777 }
                                """))
                .andExpect(status().isOk());

        // At T=59s, near rider is still online and returned first (closest)
        MutableClockConfig.setNow(Instant.parse("2026-12-23T10:00:59Z"));
        List<NearbyRider> at59s = locationService.findNearbyOnlineRiders(19.0760, 72.8777, 5.0, 10);
        assertThat(at59s).extracting(NearbyRider::riderId).containsExactly(nearId, farId);
        assertThat(at59s.get(0).distanceKm()).isLessThan(at59s.get(1).distanceKm());

        // At T=60s, near rider has been silent for 60s -> excluded, only far rider remains online
        MutableClockConfig.setNow(Instant.parse("2026-12-23T10:01:00Z"));
        List<NearbyRider> at60s = locationService.findNearbyOnlineRiders(19.0760, 72.8777, 5.0, 10);
        assertThat(at60s).extracting(NearbyRider::riderId).containsExactly(farId);
        assertThat(locationService.getRiderLocation(nearId)).isPresent()
                .get().satisfies(snap -> assertThat(snap.online()).isFalse());

        // Eviction removes near rider from GEO/last_seen while retaining last known hash for tracking diagnostics
        long evicted = locationService.evictStaleRiders();
        assertThat(evicted).isEqualTo(1L);
        assertThat(locationService.getRiderLocation(nearId)).isPresent()
                .get().satisfies(snap -> assertThat(snap.online()).isFalse());
    }
}
