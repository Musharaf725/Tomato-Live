package com.tomatolive.restaurant.repo;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.tomatolive.restaurant.domain.RestaurantProfile;

public interface RestaurantProfileRepository extends JpaRepository<RestaurantProfile, UUID> {
}
