package com.tomatolive.support;

import org.junit.jupiter.api.AfterEach;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

@SpringBootTest(properties = {"app.eval.enabled=true", "spring.ai.openai.api-key=not-configured"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@RecordApplicationEvents
@Import(AbstractIntegrationTest.SharedTestClockConfig.class)
public abstract class AbstractIntegrationTest {

    @TestConfiguration
    public static class SharedTestClockConfig {
        private static final AtomicReference<Instant> FIXED_NOW = new AtomicReference<>(null);

        public static void setFixedNow(Instant instant) {
            FIXED_NOW.set(instant);
        }

        public static void resetToSystemClock() {
            FIXED_NOW.set(null);
        }

        public static Instant currentInstant() {
            Instant fixed = FIXED_NOW.get();
            return fixed != null ? fixed : Instant.now();
        }

        @Bean
        @Primary
        public Clock sharedTestClock() {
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
                    return currentInstant();
                }
            };
        }
    }

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("tomatolive_test")
                    .withUsername("tomatolive")
                    .withPassword("tomatolive_test_pass");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    protected static final RabbitMQContainer RABBITMQ =
            new RabbitMQContainer(DockerImageName.parse("rabbitmq:3.13-management-alpine"))
                    .withStartupTimeout(java.time.Duration.ofMinutes(3));

    static {
        Startables.deepStart(POSTGRES, REDIS, RABBITMQ).join();
    }

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);

        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));

        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);
    }

    @AfterEach
    void resetSharedTestClock() {
        SharedTestClockConfig.resetToSystemClock();
    }
}
