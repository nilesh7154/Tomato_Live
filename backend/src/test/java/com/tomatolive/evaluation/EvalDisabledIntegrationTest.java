package com.tomatolive.evaluation;

import com.tomatolive.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = {
        "app.eval.enabled=false",
        "app.scheduling.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EvalDisabledIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void evalEndpointBlockedWhenDisabled() throws Exception {
        String body = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": { "lat": 19.076, "lng": 72.8777 },
                  "rider_capacity": 2
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is4xxClientError());
    }
}
