package com.tomatolive.restaurant.domain;

import java.util.UUID;

import com.tomatolive.auth.domain.UserAccount;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "restaurants")
public class RestaurantProfile {

	@Id
	private UUID id;

	@MapsId
	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "id")
	private UserAccount user;

	private Double lat;

	private Double lng;

	protected RestaurantProfile() {
	}

	public RestaurantProfile(UserAccount user, Double lat, Double lng) {
		this.user = user;
		this.lat = lat;
		this.lng = lng;
	}

	public UUID getId() {
		return id;
	}

	public Double getLat() {
		return lat;
	}

	public Double getLng() {
		return lng;
	}
}
