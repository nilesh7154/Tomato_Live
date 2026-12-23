package com.tomatolive.auth;

import java.util.UUID;

public record MeResponse(
        UUID userId,
        UUID actorId,
        String email,
        String fullName,
        UserRole role
) {
}
