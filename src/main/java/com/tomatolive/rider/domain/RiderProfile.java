package com.tomatolive.rider.domain;

import java.util.UUID;

import com.tomatolive.auth.domain.UserAccount;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "riders")
public class RiderProfile {

	@Id
	private UUID id;

	@MapsId
	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "id")
	private UserAccount user;

	@Column(nullable = false)
	private int capacity;

	@Column(name = "active_count", nullable = false)
	private int activeCount;

	private Double lat;

	private Double lng;

	protected RiderProfile() {
	}

	public RiderProfile(UserAccount user, int capacity, Double lat, Double lng) {
		this.user = user;
		this.capacity = capacity;
		this.activeCount = 0;
		this.lat = lat;
		this.lng = lng;
	}

	public UUID getId() {
		return id;
	}

	public int getCapacity() {
		return capacity;
	}

	public int getActiveCount() {
		return activeCount;
	}

	public Double getLat() {
		return lat;
	}

	public Double getLng() {
		return lng;
	}
}
