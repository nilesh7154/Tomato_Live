package com.tomatolive.security;

import com.tomatolive.auth.User;
import com.tomatolive.auth.UserRepository;
import com.tomatolive.auth.UserRole;
import com.tomatolive.customer.CustomerRepository;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.rider.RiderRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;

    public CustomUserDetailsService(
            UserRepository userRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository
    ) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        User user = userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));

        UUID actorId = resolveActorId(user.getId(), user.getRole());
        return new AuthenticatedUser(
                user.getId(),
                actorId,
                user.getEmail(),
                user.getPasswordHash(),
                user.getRole(),
                user.isActive()
        );
    }

    public UUID resolveActorId(UUID userId, UserRole role) {
        return switch (role) {
            case CUSTOMER -> customerRepository.findByUserId(userId).map(c -> c.getId()).orElse(null);
            case RESTAURANT -> restaurantRepository.findByUserId(userId).map(r -> r.getId()).orElse(null);
            case RIDER -> riderRepository.findByUserId(userId).map(r -> r.getId()).orElse(null);
            case ADMIN -> null;
        };
    }
}
