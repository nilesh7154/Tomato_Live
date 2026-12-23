package com.tomatolive.security;

import com.tomatolive.auth.UserRole;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.UnauthorizedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static AuthenticatedUser requireCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
        }
        return user;
    }

    public static void requireRiderAccess(AuthenticatedUser user, UUID riderId) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.RIDER || user.actorId() == null || !user.actorId().equals(riderId)) {
            throw new ForbiddenException("FORBIDDEN", "You can only access your own rider resources");
        }
    }

    public static void requireCustomerAccess(AuthenticatedUser user, UUID customerId) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.CUSTOMER || user.actorId() == null || !user.actorId().equals(customerId)) {
            throw new ForbiddenException("FORBIDDEN", "You can only access your own customer resources");
        }
    }

    public static void requireRestaurantAccess(AuthenticatedUser user, UUID restaurantId) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.RESTAURANT || user.actorId() == null || !user.actorId().equals(restaurantId)) {
            throw new ForbiddenException("FORBIDDEN", "You can only access your own restaurant resources");
        }
    }
}
