package com.tomatolive.support;

import com.tomatolive.config.PaymentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.eval.enabled=true","spring.ai.openai.api-key=not-configured"})
class SimulationIT extends AbstractIntegrationTest {
    @LocalServerPort int port;
    @Autowired PaymentProperties payment;

    @Test
    void runIsolatedSimulation() throws Exception {
        var process = new ProcessBuilder("python", "../simulator/run.py", "--url", "http://localhost:" + port,
                "--riders", System.getProperty("riders", "3"), "--orders", System.getProperty("orders", "5"),
                "--seconds", System.getProperty("seconds", "90")).redirectErrorStream(true);
        process.environment().put("PAYMENT_WEBHOOK_SECRET", payment.webhookSecret());
        var child = process.start();
        try (var output = child.inputReader()) {
            output.lines().forEach(System.out::println);
        }
        assertEquals(0, child.waitFor());
    }
}
