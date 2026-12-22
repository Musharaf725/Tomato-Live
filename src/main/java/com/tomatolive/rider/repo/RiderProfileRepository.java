package com.tomatolive.rider.repo;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.tomatolive.rider.domain.RiderProfile;

public interface RiderProfileRepository extends JpaRepository<RiderProfile, UUID> {
}
