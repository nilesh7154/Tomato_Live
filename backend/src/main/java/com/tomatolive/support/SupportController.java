package com.tomatolive.support;

import com.fasterxml.jackson.annotation.*;
import com.tomatolive.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
public record SupportController(SupportService service) {
    public record Question(@NotNull @JsonProperty("order_id") @JsonAlias("orderId") UUID orderId,
                           @NotBlank @Size(max = 500) @JsonAlias("message") String question) {}

    @PostMapping("/api/support/ask")
    public SupportService.Answer ask(@Valid @RequestBody Question request) {
        return service.ask(SecurityUtils.requireCurrentUser(), request);
    }
}
