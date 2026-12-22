package com.tomatolive.auth.service;

import java.util.Locale;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.auth.api.AuthResponse;
import com.tomatolive.auth.api.LoginRequest;
import com.tomatolive.auth.api.RegisterRequest;
import com.tomatolive.auth.domain.UserAccount;
import com.tomatolive.auth.domain.UserRole;
import com.tomatolive.auth.repo.UserAccountRepository;
import com.tomatolive.common.api.ApiException;
import com.tomatolive.restaurant.domain.RestaurantProfile;
import com.tomatolive.restaurant.repo.RestaurantProfileRepository;
import com.tomatolive.rider.domain.RiderProfile;
import com.tomatolive.rider.repo.RiderProfileRepository;

@Service
public class AuthService {

	private final UserAccountRepository userRepository;
	private final RiderProfileRepository riderRepository;
	private final RestaurantProfileRepository restaurantRepository;
	private final PasswordEncoder passwordEncoder;
	private final JwtTokenService tokenService;

	public AuthService(
			UserAccountRepository userRepository,
			RiderProfileRepository riderRepository,
			RestaurantProfileRepository restaurantRepository,
			PasswordEncoder passwordEncoder,
			JwtTokenService tokenService) {
		this.userRepository = userRepository;
		this.riderRepository = riderRepository;
		this.restaurantRepository = restaurantRepository;
		this.passwordEncoder = passwordEncoder;
		this.tokenService = tokenService;
	}

	@Transactional
	public AuthResponse register(RegisterRequest request) {
		UserRole role = parseRegistrationRole(request.role());
		String email = normalizeEmail(request.email());
		validateBcryptPasswordLength(request.password());
		if (userRepository.existsByEmail(email)) {
			throw new ApiException(HttpStatus.CONFLICT, "email_in_use", "An account with this email already exists");
		}
		validateCoordinatePair(request.lat(), request.lng());

		UserAccount user = new UserAccount(
				UUID.randomUUID(), email, passwordEncoder.encode(request.password()), role);
		user = userRepository.save(user);
		saveRoleProfile(user, role, request.capacity(), request.lat(), request.lng());
		return response(user);
	}

	@Transactional(readOnly = true)
	public AuthResponse login(LoginRequest request) {
		String email = normalizeEmail(request.email());
		if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials",
					"Email or password is incorrect");
		}
		UserAccount user = userRepository.findByEmail(email)
				.filter(account -> passwordEncoder.matches(request.password(), account.getPasswordHash()))
				.orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials",
						"Email or password is incorrect"));
		return response(user);
	}

	@Transactional
	public void ensureAdmin(String emailValue, String password) {
		boolean emailProvided = emailValue != null && !emailValue.isBlank();
		boolean passwordProvided = password != null && !password.isBlank();
		if (!emailProvided && !passwordProvided) {
			return;
		}
		if (!emailProvided || !passwordProvided) {
			throw new IllegalStateException("ADMIN_EMAIL and ADMIN_PASSWORD must be configured together");
		}

		String email = normalizeEmail(emailValue);
		UserAccount existing = userRepository.findByEmail(email).orElse(null);
		if (existing != null) {
			if (existing.getRole() != UserRole.ADMIN) {
				throw new IllegalStateException("Configured admin email is already assigned to a non-admin account");
			}
			existing.changePasswordHash(passwordEncoder.encode(password));
			return;
		}
		userRepository.save(new UserAccount(
				UUID.randomUUID(), email, passwordEncoder.encode(password), UserRole.ADMIN));
	}

	private UserRole parseRegistrationRole(String roleValue) {
		try {
			UserRole role = UserRole.valueOf(roleValue.toUpperCase(Locale.ROOT));
			if (role == UserRole.ADMIN) {
				throw new IllegalArgumentException();
			}
			return role;
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_role",
					"Registration is limited to customer, restaurant, and rider roles");
		}
	}

	private void saveRoleProfile(UserAccount user, UserRole role, Integer capacity, Double lat, Double lng) {
		if (role == UserRole.RIDER) {
			riderRepository.save(new RiderProfile(user, capacity == null ? 2 : capacity, lat, lng));
		} else if (role == UserRole.RESTAURANT) {
			restaurantRepository.save(new RestaurantProfile(user, lat, lng));
		}
	}

	private void validateCoordinatePair(Double lat, Double lng) {
		if ((lat == null) != (lng == null)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_coordinates",
					"Both lat and lng must be supplied together");
		}
	}

	private void validateBcryptPasswordLength(String password) {
		if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_password",
					"Password must not exceed 72 UTF-8 bytes");
		}
	}

	private AuthResponse response(UserAccount user) {
		return new AuthResponse(user.getId(), user.getEmail(), user.getRole().name(), tokenService.issue(user));
	}

	private String normalizeEmail(String email) {
		return email.trim().toLowerCase(Locale.ROOT);
	}
}
