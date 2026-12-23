package com.tomatolive.eval.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.auth.domain.UserAccount;
import com.tomatolive.auth.domain.UserRole;
import com.tomatolive.auth.repo.UserAccountRepository;
import com.tomatolive.auth.service.JwtTokenService;
import com.tomatolive.eval.api.EvalActorsRequest;
import com.tomatolive.eval.api.EvalActorsResponse;
import com.tomatolive.restaurant.domain.RestaurantProfile;
import com.tomatolive.restaurant.repo.RestaurantProfileRepository;
import com.tomatolive.rider.domain.RiderProfile;
import com.tomatolive.rider.repo.RiderProfileRepository;
import com.tomatolive.dispatch.repo.DispatchRepository;

@Service
public class EvalActorService {

	private final UserAccountRepository userRepository;
	private final RiderProfileRepository riderRepository;
	private final RestaurantProfileRepository restaurantRepository;
	private final PasswordEncoder passwordEncoder;
	private final JwtTokenService tokenService;
	private final DispatchRepository dispatchRepository;

	public EvalActorService(
			UserAccountRepository userRepository,
			RiderProfileRepository riderRepository,
			RestaurantProfileRepository restaurantRepository,
			PasswordEncoder passwordEncoder,
			JwtTokenService tokenService,
			DispatchRepository dispatchRepository) {
		this.userRepository = userRepository;
		this.riderRepository = riderRepository;
		this.restaurantRepository = restaurantRepository;
		this.passwordEncoder = passwordEncoder;
		this.tokenService = tokenService;
		this.dispatchRepository = dispatchRepository;
	}

	@Transactional
	public EvalActorsResponse create(EvalActorsRequest request) {
		String encodedPassword = passwordEncoder.encode(UUID.randomUUID().toString());
		EvalActorsRequest.Near near = request.near();
		List<UserAccount> users = new ArrayList<>(
				request.riders() + request.restaurants() + request.customers());
		createUsers(users, request.riders(), UserRole.RIDER, encodedPassword);
		createUsers(users, request.restaurants(), UserRole.RESTAURANT, encodedPassword);
		createUsers(users, request.customers(), UserRole.CUSTOMER, encodedPassword);
		List<UserAccount> savedUsers = userRepository.saveAll(users);
		List<UserAccount> riders = savedUsers.stream().filter(user -> user.getRole() == UserRole.RIDER).toList();
		List<UserAccount> restaurants = savedUsers.stream()
				.filter(user -> user.getRole() == UserRole.RESTAURANT).toList();
		List<UserAccount> customers = savedUsers.stream().filter(user -> user.getRole() == UserRole.CUSTOMER).toList();

		riderRepository.saveAllAndFlush(riders.stream()
				.map(user -> new RiderProfile(user, request.riderCapacity(), near.lat(), near.lng()))
				.toList());
		riders.forEach(user -> dispatchRepository.upsertLocation(user.getId(), near.lat(), near.lng()));
		restaurantRepository.saveAll(restaurants.stream()
				.map(user -> new RestaurantProfile(user, near.lat(), near.lng()))
				.toList());

		return new EvalActorsResponse(
				riders.stream()
						.map(user -> new EvalActorsResponse.RiderActor(
								user.getId(), tokenService.issue(user), request.riderCapacity()))
						.toList(),
				restaurants.stream()
						.map(user -> new EvalActorsResponse.BasicActor(user.getId(), tokenService.issue(user)))
						.toList(),
				customers.stream()
						.map(user -> new EvalActorsResponse.BasicActor(user.getId(), tokenService.issue(user)))
						.toList());
	}

	private void createUsers(List<UserAccount> allUsers, int count, UserRole role, String encodedPassword) {
		for (int index = 0; index < count; index++) {
			UUID id = UUID.randomUUID();
			UserAccount user = new UserAccount(
					id, id + "@eval.tomato.invalid", encodedPassword, role);
			allUsers.add(user);
		}
	}
}
