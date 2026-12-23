package com.tomatolive.auth;

import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.customer.Customer;
import com.tomatolive.customer.CustomerRepository;
import com.tomatolive.location.RiderLocationService;
import com.tomatolive.restaurant.Restaurant;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.rider.Rider;
import com.tomatolive.rider.RiderRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.JwtService;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final RiderLocationService riderLocationService;
    private final Clock clock;

    public AuthService(
            UserRepository userRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            PasswordEncoder passwordEncoder,
            AuthenticationManager authenticationManager,
            JwtService jwtService,
            RiderLocationService riderLocationService,
            Clock clock
    ) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
        this.riderLocationService = riderLocationService;
        this.clock = clock;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (request.role() == UserRole.ADMIN) {
            throw new ForbiddenException("ADMIN_REGISTRATION_FORBIDDEN", "Self-registration as ADMIN is not allowed");
        }

        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ConflictException("EMAIL_EXISTS", "An account with this email already exists");
        }

        Instant now = clock.instant();
        UUID userId = UUID.randomUUID();
        User user = new User(
                userId,
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                request.role(),
                request.fullName().trim(),
                now
        );
        userRepository.save(user);

        UUID actorId = createRoleActor(user, request, now);
        String token = jwtService.generateToken(userId, actorId, user.getEmail(), user.getRole());

        return new AuthResponse(userId, actorId, user.getEmail(), user.getFullName(), user.getRole(), token);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(normalizedEmail, request.password())
        );

        AuthenticatedUser principal = (AuthenticatedUser) authentication.getPrincipal();
        User user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new IllegalStateException("Authenticated user missing from repository"));

        String token = jwtService.generateToken(
                principal.userId(),
                principal.actorId(),
                principal.email(),
                principal.role()
        );
        return new AuthResponse(
                principal.userId(),
                principal.actorId(),
                principal.email(),
                user.getFullName(),
                principal.role(),
                token
        );
    }

    @Transactional(readOnly = true)
    public MeResponse me(AuthenticatedUser principal) {
        User user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new IllegalStateException("Authenticated user missing from repository"));
        return new MeResponse(
                user.getId(),
                principal.actorId(),
                user.getEmail(),
                user.getFullName(),
                user.getRole()
        );
    }

    private UUID createRoleActor(User user, RegisterRequest request, Instant now) {
        UUID actorId = UUID.randomUUID();
        return switch (request.role()) {
            case CUSTOMER -> {
                Customer customer = new Customer(
                        actorId,
                        user,
                        request.phone(),
                        request.lat(),
                        request.lng(),
                        now
                );
                customerRepository.save(customer);
                yield actorId;
            }
            case RESTAURANT -> {
                if (request.lat() == null || request.lng() == null) {
                    throw new BadRequestException("MISSING_COORDINATES",
                            "Restaurant registration requires lat and lng coordinates");
                }
                String name = (request.restaurantName() != null && !request.restaurantName().isBlank())
                        ? request.restaurantName().trim()
                        : user.getFullName();
                Restaurant restaurant = new Restaurant(
                        actorId,
                        user,
                        name,
                        request.lat(),
                        request.lng(),
                        request.address(),
                        now
                );
                restaurantRepository.save(restaurant);
                yield actorId;
            }
            case RIDER -> {
                int capacity = request.capacity() != null ? request.capacity() : 1;
                Rider rider = new Rider(
                        actorId,
                        user,
                        capacity,
                        request.lat(),
                        request.lng(),
                        (request.lat() != null && request.lng() != null) ? now : null,
                        now
                );
                riderRepository.save(rider);
                if (request.lat() != null && request.lng() != null) {
                    riderLocationService.seedLocation(actorId, request.lat(), request.lng(), now);
                }
                yield actorId;
            }
            case ADMIN -> throw new ForbiddenException("ADMIN_REGISTRATION_FORBIDDEN",
                    "Self-registration as ADMIN is not allowed");
        };
    }
}
