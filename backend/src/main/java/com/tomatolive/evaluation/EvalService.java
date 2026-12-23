package com.tomatolive.evaluation;

import com.tomatolive.auth.User;
import com.tomatolive.auth.UserRepository;
import com.tomatolive.auth.UserRole;
import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.config.EvalProperties;
import com.tomatolive.customer.Customer;
import com.tomatolive.customer.CustomerRepository;
import com.tomatolive.location.RiderLocationService;
import com.tomatolive.restaurant.Restaurant;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.rider.Rider;
import com.tomatolive.rider.RiderRepository;
import com.tomatolive.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class EvalService {

    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    private final EvalProperties evalProperties;
    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final RestaurantRepository restaurantRepository;
    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RiderLocationService riderLocationService;
    private final Clock clock;

    public EvalService(
            EvalProperties evalProperties,
            UserRepository userRepository,
            RiderRepository riderRepository,
            RestaurantRepository restaurantRepository,
            CustomerRepository customerRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            RiderLocationService riderLocationService,
            Clock clock
    ) {
        this.evalProperties = evalProperties;
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.restaurantRepository = restaurantRepository;
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.riderLocationService = riderLocationService;
        this.clock = clock;
    }

    @Transactional
    public EvalActorsResponse provisionActors(EvalActorsRequest request) {
        if (!evalProperties.enabled()) {
            throw new ForbiddenException("EVAL_DISABLED", "Evaluation endpoint is disabled");
        }

        int riderCount = request.riders();
        int restaurantCount = request.restaurants();
        int customerCount = request.customers();
        int capacity = request.riderCapacity() != null ? request.riderCapacity() : 1;

        validateBounds(riderCount, restaurantCount, customerCount, capacity);

        Instant now = clock.instant();
        // Hash one random password per batch so provisioning 300+ actors remains fast while storing valid BCrypt hashes.
        String batchPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
        double baseLat = request.near().lat();
        double baseLng = request.near().lng();

        List<User> usersToSave = new ArrayList<>(riderCount + restaurantCount + customerCount);
        List<Rider> ridersToSave = new ArrayList<>(riderCount);
        List<Restaurant> restaurantsToSave = new ArrayList<>(restaurantCount);
        List<Customer> customersToSave = new ArrayList<>(customerCount);

        List<EvalActorsResponse.RiderActor> riderResponses = new ArrayList<>(riderCount);
        List<EvalActorsResponse.ActorToken> restaurantResponses = new ArrayList<>(restaurantCount);
        List<EvalActorsResponse.ActorToken> customerResponses = new ArrayList<>(customerCount);

        for (int i = 0; i < riderCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID riderId = UUID.randomUUID();
            String email = "eval-rider-" + riderId + "@eval.tomatolive.local";
            User user = new User(userId, email, batchPasswordHash, UserRole.RIDER, "Eval Rider " + (i + 1), now);
            double[] coords = offsetNear(baseLat, baseLng, i, riderCount, 0.010);

            usersToSave.add(user);
            ridersToSave.add(new Rider(riderId, user, capacity, coords[0], coords[1], now, now));
            String token = jwtService.generateToken(userId, riderId, email, UserRole.RIDER);
            riderResponses.add(new EvalActorsResponse.RiderActor(riderId.toString(), token, capacity));
        }

        for (int i = 0; i < restaurantCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID restaurantId = UUID.randomUUID();
            String email = "eval-restaurant-" + restaurantId + "@eval.tomatolive.local";
            String name = "Eval Restaurant " + (i + 1);
            User user = new User(userId, email, batchPasswordHash, UserRole.RESTAURANT, name, now);
            double[] coords = offsetNear(baseLat, baseLng, i, restaurantCount, 0.008);

            usersToSave.add(user);
            restaurantsToSave.add(new Restaurant(restaurantId, user, name, coords[0], coords[1], "Eval District", now));
            String token = jwtService.generateToken(userId, restaurantId, email, UserRole.RESTAURANT);
            restaurantResponses.add(new EvalActorsResponse.ActorToken(restaurantId.toString(), token));
        }

        for (int i = 0; i < customerCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID customerId = UUID.randomUUID();
            String email = "eval-customer-" + customerId + "@eval.tomatolive.local";
            User user = new User(userId, email, batchPasswordHash, UserRole.CUSTOMER, "Eval Customer " + (i + 1), now);
            double[] coords = offsetNear(baseLat, baseLng, i, customerCount, 0.012);

            usersToSave.add(user);
            customersToSave.add(new Customer(customerId, user, null, coords[0], coords[1], now));
            String token = jwtService.generateToken(userId, customerId, email, UserRole.CUSTOMER);
            customerResponses.add(new EvalActorsResponse.ActorToken(customerId.toString(), token));
        }

        userRepository.saveAll(usersToSave);
        if (!ridersToSave.isEmpty()) {
            riderRepository.saveAll(ridersToSave);
            for (Rider rider : ridersToSave) {
                if (rider.getLastKnownLat() != null && rider.getLastKnownLng() != null) {
                    riderLocationService.seedLocation(
                            rider.getId(),
                            rider.getLastKnownLat(),
                            rider.getLastKnownLng(),
                            now
                    );
                }
            }
        }
        if (!restaurantsToSave.isEmpty()) {
            restaurantRepository.saveAll(restaurantsToSave);
        }
        if (!customersToSave.isEmpty()) {
            customerRepository.saveAll(customersToSave);
        }

        return new EvalActorsResponse(riderResponses, restaurantResponses, customerResponses);
    }

    private void validateBounds(int riders, int restaurants, int customers, int capacity) {
        if (riders > evalProperties.maxRiders()) {
            throw new BadRequestException("EVAL_LIMIT_EXCEEDED",
                    "Requested riders exceed limit of " + evalProperties.maxRiders());
        }
        if (restaurants > evalProperties.maxRestaurants()) {
            throw new BadRequestException("EVAL_LIMIT_EXCEEDED",
                    "Requested restaurants exceed limit of " + evalProperties.maxRestaurants());
        }
        if (customers > evalProperties.maxCustomers()) {
            throw new BadRequestException("EVAL_LIMIT_EXCEEDED",
                    "Requested customers exceed limit of " + evalProperties.maxCustomers());
        }
        if (capacity > evalProperties.maxRiderCapacity()) {
            throw new BadRequestException("EVAL_LIMIT_EXCEEDED",
                    "Requested rider_capacity exceeds limit of " + evalProperties.maxRiderCapacity());
        }
    }

    private double[] offsetNear(double baseLat, double baseLng, int index, int total, double maxDegRadius) {
        if (total <= 1) {
            return new double[]{clampLat(baseLat), clampLng(baseLng)};
        }
        double fraction = Math.sqrt((index + 0.5) / total);
        double radius = maxDegRadius * fraction;
        double angle = index * GOLDEN_ANGLE;
        double lat = clampLat(baseLat + radius * Math.sin(angle));
        double lng = clampLng(baseLng + radius * Math.cos(angle));
        return new double[]{lat, lng};
    }

    private double clampLat(double lat) {
        return Math.max(-90.0, Math.min(90.0, lat));
    }

    private double clampLng(double lng) {
        return Math.max(-180.0, Math.min(180.0, lng));
    }
}
