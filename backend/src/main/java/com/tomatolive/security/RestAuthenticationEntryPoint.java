package com.tomatolive.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.response.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;

@Component
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;
    private final Clock clock;

    public RestAuthenticationEntryPoint(ObjectMapper objectMapper, Clock clock) {
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException
    ) throws IOException {
        Object attr = request.getAttribute(JwtAuthenticationFilter.AUTH_ERROR_ATTR);
        String code = attr != null ? attr.toString() : "UNAUTHORIZED";
        String message = switch (code) {
            case "TOKEN_EXPIRED" -> "Authentication token has expired";
            case "INVALID_TOKEN" -> "Invalid authentication token";
            default -> "Authentication is required to access this resource";
        };

        ApiErrorResponse error = new ApiErrorResponse(
                clock.instant(),
                HttpStatus.UNAUTHORIZED.value(),
                code,
                message,
                request.getRequestURI()
        );
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), error);
    }
}
