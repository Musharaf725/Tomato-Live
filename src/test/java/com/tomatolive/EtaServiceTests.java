package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.tomatolive.tracking.service.EtaService;
import com.tomatolive.tracking.service.EtaService.Location;

class EtaServiceTests {

	private final EtaService etaService = new EtaService(20, 60);
	private final Location rider = new Location(37.7749, -122.4194);
	private final Location restaurant = new Location(37.7749, -122.4094);
	private final Location delivery = new Location(37.7849, -122.4094);

	@Test
	void acceptedEtaIncludesRiderToRestaurantRestaurantToDeliveryAndPrepBuffer() {
		int accepted = etaService.calculate("ACCEPTED", rider, restaurant, delivery);
		int ready = etaService.calculate("READY", rider, restaurant, delivery);

		assertEquals(60, accepted - ready);
	}

	@Test
	void readyEtaIncludesBothLegsWithoutPreparationBuffer() {
		int ready = etaService.calculate("READY", rider, restaurant, delivery);
		int firstLeg = etaService.calculate("PICKED_UP", rider, restaurant, delivery);

		assertTrue(ready > firstLeg);
	}

	@Test
	void pickedUpEtaUsesOnlyRiderToDeliveryLeg() {
		int direct = etaService.calculate("PICKED_UP", rider, restaurant, delivery);
		int routeViaRestaurant = etaService.calculate("READY", rider, restaurant, delivery);

		assertTrue(direct < routeViaRestaurant);
	}

	@Test
	void returnsNullWithoutAnAssignedRiderOrRequiredCoordinates() {
		assertNull(etaService.calculate("READY", null, restaurant, delivery));
		assertNull(etaService.calculate("READY", rider, null, delivery));
		assertNull(etaService.calculate("PICKED_UP", rider, restaurant, null));
	}

	@Test
	void activeOrdersHaveAtLeastSixtySecondsEta() {
		Location same = new Location(37.7749, -122.4194);

		assertEquals(60, etaService.calculate("READY", same, same, same));
		assertNull(etaService.calculate("DELIVERED", rider, restaurant, delivery));
		assertNull(etaService.calculate("CANCELLED", rider, restaurant, delivery));
	}
}
