package com.tomatolive.auth;

import java.util.UUID;

public record AuthResponse(
        UUID userId,
        UUID actorId,
        String email,
        String fullName,
        UserRole role,
        String token
) {
}
