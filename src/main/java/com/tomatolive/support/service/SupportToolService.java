package com.tomatolive.support.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.tomatolive.support.domain.DelayReason;
import com.tomatolive.support.repo.SupportRepository;
import com.tomatolive.support.repo.SupportRepository.Offer;
import com.tomatolive.support.repo.SupportRepository.StatusHistory;
import com.tomatolive.support.repo.SupportRepository.SupportOrder;
import com.tomatolive.tracking.service.EtaService;
import com.tomatolive.tracking.service.EtaService.Location;

@Service
public class SupportToolService {

	private final SupportRepository repository;
	private final DelayClassifier delayClassifier;
	private final EtaService etaService;

	public SupportToolService(
			SupportRepository repository,
			DelayClassifier delayClassifier,
			EtaService etaService) {
		this.repository = repository;
		this.delayClassifier = delayClassifier;
		this.etaService = etaService;
	}

	public ToolOutput invoke(
			String toolName, UUID requestedOrderId, UUID allowedOrderId, Caller caller) {
		if ("list_my_recent_orders".equals(toolName)) {
			List<SupportRepository.RecentOrder> orders = repository.findRecentOrders(caller.actorId());
			return new ToolOutput(orders, !orders.isEmpty(), orders.stream()
					.map(SupportRepository.RecentOrder::id).toList(), null);
		}
		if (!List.of("get_order_status", "get_rider_tracking", "get_dispatch_history").contains(toolName)) {
			return notFound();
		}

		UUID orderId = requestedOrderId == null ? allowedOrderId : requestedOrderId;
		if (orderId == null || !orderId.equals(allowedOrderId)) {
			return notFound();
		}
		SupportOrder order = findAccessibleOrder(orderId, caller);
		if (order == null) {
			return notFound();
		}
		DelayClassifier.Classification classification = classify(order);
		Object output = switch (toolName) {
			case "get_order_status" -> orderStatus(order, classification);
			case "get_rider_tracking" -> riderTracking(order, classification);
			case "get_dispatch_history" -> dispatchHistory(order, classification);
			default -> throw new IllegalStateException("Unknown support tool: " + toolName);
		};
		return new ToolOutput(output, true, List.of(order.id()), classification.reason());
	}

	public List<RecentOrderResult> recentOrders(Caller caller) {
		return repository.findRecentOrders(caller.actorId()).stream()
				.map(order -> new RecentOrderResult(order.id(), order.status()))
				.toList();
	}

	public UUID mostRecentActiveOrder(Caller caller) {
		return repository.findMostRecentActiveOrderId(caller.actorId()).orElse(null);
	}

	public AdminDelayResult delayedOrders(Instant now) {
		List<AdminDelayResult.DelayedOrder> delayed = new ArrayList<>();
		for (SupportOrder order : repository.findActiveOrders()) {
			DelayClassifier.Classification classification = classify(order, now);
			if (classification.reason() != DelayReason.NOT_DELAYED
					&& classification.reason() != DelayReason.UNKNOWN
					&& classification.reason() != DelayReason.CANCELLED_ORDER) {
				delayed.add(new AdminDelayResult.DelayedOrder(
						order.id(), order.status(), classification.reason(),
						classification.evidence(), classification.ageSeconds()));
			}
		}
		return new AdminDelayResult(delayed);
	}

	public boolean visibleOrderExists(UUID orderId, Caller caller) {
		return findAccessibleOrder(orderId, caller) != null;
	}

	public boolean orderExists(UUID orderId) {
		return repository.orderExists(orderId);
	}

	private SupportOrder findAccessibleOrder(UUID orderId, Caller caller) {
		boolean admin = caller.roles().contains("ADMIN");
		if (!admin && !caller.roles().contains("CUSTOMER")) {
			return null;
		}
		return repository.findOrder(orderId, caller.actorId(), admin).orElse(null);
	}

	private ToolOutput notFound() {
		return new ToolOutput(Map.of("found", false, "message", "not found"), false, List.of(), null);
	}

	private Object orderStatus(SupportOrder order, DelayClassifier.Classification classification) {
		return new OrderStatusResult(
				order.id(), order.status(), order.paymentStatus(), order.total(),
				order.createdAt(), order.updatedAt(), repository.findStatusHistory(order.id()),
				classification.reason(), classification.evidence());
	}

	private Object riderTracking(SupportOrder order, DelayClassifier.Classification classification) {
		Integer eta = eta(order);
		return new RiderTrackingResult(
				order.id(),
				order.riderId() != null,
				order.riderId(),
				order.riderLat(),
				order.riderLng(),
				order.locationAgeSeconds(),
				order.riderId() != null && order.riderOnline()
						&& order.locationAgeSeconds() != null && order.locationAgeSeconds() <= 60,
				eta,
				classification.reason(),
				classification.evidence());
	}

	private Object dispatchHistory(SupportOrder order, DelayClassifier.Classification classification) {
		List<Offer> offers = repository.findOffers(order.id());
		long expired = offers.stream().filter(offer -> "EXPIRED".equals(offer.status())).count();
		long rejected = offers.stream().filter(offer -> "REJECTED".equals(offer.status())).count();
		Instant readyAt = repository.findLatestStatusAt(order.id(), "READY");
		long secondsSinceReady = readyAt == null ? 0
				: Math.max(0, Duration.between(readyAt, Instant.now()).getSeconds());
		return new DispatchHistoryResult(
				order.id(), offers, expired, rejected, secondsSinceReady,
				classification.reason(), classification.evidence());
	}

	private DelayClassifier.Classification classify(SupportOrder order) {
		return classify(order, Instant.now());
	}

	private DelayClassifier.Classification classify(SupportOrder order, Instant now) {
		Instant statusSince = repository.findLatestStatusAt(order.id(), order.status());
		Instant readyAt = "READY".equals(order.status())
				? statusSince : repository.findLatestStatusAt(order.id(), "READY");
		int expired = (int) repository.findOffers(order.id()).stream()
				.filter(offer -> "EXPIRED".equals(offer.status())).count();
		Integer eta = eta(order);
		return delayClassifier.classify(new DelayClassifier.Observation(
				order.status(),
				order.paymentStatus(),
				order.createdAt(),
				statusSince,
				readyAt,
				order.riderId() != null,
				order.riderId() != null && repository.hasAcceptedOffer(order.id()),
				expired,
				order.riderOnline(),
				order.locationAgeSeconds(),
				eta,
				now));
	}

	private Integer eta(SupportOrder order) {
		return etaService.calculate(
				order.status(),
				order.riderLat() == null || order.riderLng() == null
						? null : new Location(order.riderLat(), order.riderLng()),
				new Location(order.restaurantLat(), order.restaurantLng()),
				new Location(order.deliveryLat(), order.deliveryLng()));
	}

	public record Caller(UUID actorId, List<String> roles) {
		public Caller {
			roles = List.copyOf(roles);
		}
	}

	public record ToolOutput(
			Object data, boolean hasData, List<UUID> sourceOrderIds, DelayReason delayReason) {
		public ToolOutput {
			sourceOrderIds = List.copyOf(sourceOrderIds);
		}
	}

	public record RecentOrderResult(UUID id, String status) {
	}

	public record OrderStatusResult(
			UUID orderId,
			String status,
			String paymentStatus,
			java.math.BigDecimal total,
			Instant createdAt,
			Instant updatedAt,
			List<StatusHistory> statusHistory,
			DelayReason delayReason,
			String delayEvidence) {
	}

	public record RiderTrackingResult(
			UUID orderId,
			boolean assigned,
			UUID riderId,
			Double lat,
			Double lng,
			Long locationAgeSeconds,
			boolean online,
			Integer etaSeconds,
			DelayReason delayReason,
			String delayEvidence) {
	}

	public record DispatchHistoryResult(
			UUID orderId,
			List<Offer> offers,
			long expiredCount,
			long rejectedCount,
			long secondsSinceReady,
			DelayReason delayReason,
			String delayEvidence) {
	}

	public record AdminDelayResult(List<AdminDelayResult.DelayedOrder> orders) {
		public record DelayedOrder(
				UUID orderId, String status, DelayReason reason, String evidence, long ageSeconds) {
		}
	}
}
