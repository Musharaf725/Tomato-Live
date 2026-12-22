package com.tomatolive.orders.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.dispatch.service.DispatchLifecycleService;
import com.tomatolive.orders.api.CreateOrderRequest;
import com.tomatolive.orders.api.OrderDetailsResponse;
import com.tomatolive.orders.api.OrderResponse;
import com.tomatolive.orders.repo.OrderRepository;
import com.tomatolive.orders.repo.OrderRepository.IdempotencyRecord;
import com.tomatolive.orders.repo.OrderRepository.ItemRecord;
import com.tomatolive.orders.repo.OrderRepository.OrderRecord;
import com.tomatolive.tracking.domain.TrackingEvents.OrderStatusChanged;
import com.tomatolive.tracking.service.TrackingService;

@Service
public class OrderService {

	private static final BigDecimal MAX_ORDER_TOTAL = new BigDecimal("9999999999.99");

	private final OrderRepository orderRepository;
	private final DispatchLifecycleService dispatchLifecycleService;
	private final TrackingService trackingService;
	private final ApplicationEventPublisher eventPublisher;

	public OrderService(
			OrderRepository orderRepository,
			DispatchLifecycleService dispatchLifecycleService,
			TrackingService trackingService,
			ApplicationEventPublisher eventPublisher) {
		this.orderRepository = orderRepository;
		this.dispatchLifecycleService = dispatchLifecycleService;
		this.trackingService = trackingService;
		this.eventPublisher = eventPublisher;
	}

	@Transactional
	public CreatedOrder create(UUID customerId, String idempotencyKey, CreateOrderRequest request) {
		String requestHash = requestHash(request);
		int inserted = orderRepository.insertIdempotencyKey(customerId, idempotencyKey, requestHash);
		if (inserted == 0) {
			IdempotencyRecord existing = orderRepository.findIdempotencyKey(customerId, idempotencyKey)
					.orElseThrow(() -> new IllegalStateException("Conflicting idempotency key was not found"));
			if (!MessageDigest.isEqual(
					existing.requestHash().getBytes(StandardCharsets.US_ASCII),
					requestHash.getBytes(StandardCharsets.US_ASCII))) {
				throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
						"Idempotency-Key was already used with a different request");
			}
			if (existing.orderId() == null) {
				throw new IllegalStateException("Committed idempotency key has no order");
			}
			OrderRecord order = orderRepository.findOrder(existing.orderId())
					.orElseThrow(() -> new IllegalStateException("Idempotency key references a missing order"));
			return new CreatedOrder(toResponse(order), true);
		}

		if (!"restaurant".equals(orderRepository.findUserRole(request.restaurantId()).orElse(null))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESTAURANT",
					"restaurant_id must identify a restaurant account");
		}

		List<ItemRecord> items = request.items().stream()
				.map(item -> new ItemRecord(item.name(), item.quantity(), item.unitPrice()))
				.toList();
		BigDecimal total = items.stream()
				.map(item -> item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())))
				.reduce(BigDecimal.ZERO, BigDecimal::add)
				.setScale(2);
		if (total.compareTo(MAX_ORDER_TOTAL) > 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_TOTAL",
					"Order total exceeds the supported amount");
		}

		UUID orderId = UUID.randomUUID();
		orderRepository.insertOrder(orderId, customerId, request.restaurantId(), total,
				request.deliveryLat(), request.deliveryLng());
		orderRepository.insertItems(orderId, items);
		orderRepository.attachOrderToIdempotencyKey(customerId, idempotencyKey, orderId);
		return new CreatedOrder(new OrderResponse(orderId, "PLACED", total), false);
	}

	@Transactional
	public OrderResponse updateStatus(UUID orderId, UUID actorId, boolean admin, String requestedStatus) {
		String target = parseStatus(requestedStatus);
		OrderRecord order = orderRepository.findOrder(orderId)
				.orElseThrow(() -> notFound(orderId));
		authorizeTransitionActor(order, actorId, admin, target);

		if (order.status().equals(target)) {
			return toResponse(order);
		}

		if (target.equals("ACCEPTED") && order.paymentStatus().equals("UNPAID")) {
			throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REQUIRED",
					"Payment must be completed before the restaurant accepts the order");
		}

		if (!isLegalTransition(order, actorId, admin, target)) {
			throw new ApiException(HttpStatus.CONFLICT, "ILLEGAL_TRANSITION",
					"Order cannot transition from " + order.status() + " to " + target);
		}

		boolean requirePaid = target.equals("ACCEPTED");
		int updated = orderRepository.updateStatus(orderId, order.status(), target, requirePaid);
		if (updated == 0) {
			OrderRecord latest = orderRepository.findOrder(orderId)
					.orElseThrow(() -> notFound(orderId));
			if (latest.status().equals(target)) {
				authorizeTransitionActor(latest, actorId, admin, target);
				return toResponse(latest);
			}
			throw new ApiException(HttpStatus.CONFLICT, "ILLEGAL_TRANSITION",
					"Order status changed before the requested transition could be applied");
		}

		orderRepository.insertHistory(orderId, order.status(), target, actorId);
		if (target.equals("READY") || target.equals("CANCELLED")) {
			orderRepository.insertOutboxEvent(orderId, "ORDER_" + target);
		}
		if (target.equals("CANCELLED")) {
			dispatchLifecycleService.cancelLiveOffersForOrder(orderId);
		} else if (target.equals("DELIVERED")) {
			dispatchLifecycleService.releaseCapacityForDeliveredOrder(orderId, order.riderId());
		}
		eventPublisher.publishEvent(new OrderStatusChanged(orderId, target, Instant.now()));
		return new OrderResponse(order.id(), target, order.total());
	}

	@Transactional(readOnly = true)
	public OrderDetailsResponse get(UUID orderId, UUID actorId, boolean admin) {
		OrderRecord order = orderRepository.findOrder(orderId)
				.orElseThrow(() -> notFound(orderId));
		if (!admin
				&& !actorId.equals(order.customerId())
				&& !actorId.equals(order.restaurantId())
				&& !actorId.equals(order.riderId())) {
			throw forbidden();
		}
		List<OrderDetailsResponse.Item> items = orderRepository.findItems(orderId).stream()
				.map(item -> new OrderDetailsResponse.Item(item.name(), item.quantity(), item.unitPrice()))
				.toList();
		Integer etaSeconds = trackingService.etaSeconds(trackingService.findOrder(orderId));
		return new OrderDetailsResponse(
				order.id(), order.status(), order.total(), order.paymentStatus(),
				order.restaurantId(), order.customerId(), order.riderId(), etaSeconds, items);
	}

	private void authorizeTransitionActor(OrderRecord order, UUID actorId, boolean admin, String target) {
		boolean restaurantOwner = actorId.equals(order.restaurantId())
				&& "restaurant".equals(orderRepository.findUserRole(actorId).orElse(null));
		boolean assignedRider = actorId.equals(order.riderId())
				&& "rider".equals(orderRepository.findUserRole(actorId).orElse(null));
		boolean customerOwner = actorId.equals(order.customerId())
				&& "customer".equals(orderRepository.findUserRole(actorId).orElse(null));

		boolean allowed = switch (target) {
			case "ACCEPTED", "READY" -> admin || restaurantOwner;
			case "PICKED_UP", "DELIVERED" -> admin || assignedRider;
			case "CANCELLED" -> admin || restaurantOwner || customerOwner;
			default -> false;
		};
		if (!allowed) {
			throw forbidden();
		}
	}

	private boolean isLegalTransition(OrderRecord order, UUID actorId, boolean admin, String target) {
		return switch (target) {
			case "ACCEPTED" -> order.status().equals("PLACED");
			case "READY" -> order.status().equals("ACCEPTED");
			case "PICKED_UP" -> order.status().equals("READY");
			case "DELIVERED" -> order.status().equals("PICKED_UP");
			case "CANCELLED" -> {
				boolean customerOwner = actorId.equals(order.customerId()) && !admin;
				if (customerOwner) {
					yield order.status().equals("PLACED") || order.status().equals("ACCEPTED");
				}
				yield order.status().equals("PLACED")
						|| order.status().equals("ACCEPTED")
						|| order.status().equals("READY");
			}
			default -> false;
		};
	}

	private String parseStatus(String value) {
		if (value == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status is required");
		}
		String status = value.toUpperCase(Locale.ROOT);
		if (!List.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED").contains(status)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status is not recognized");
		}
		return status;
	}

	private String requestHash(CreateOrderRequest request) {
		StringBuilder canonical = new StringBuilder();
		append(canonical, request.restaurantId().toString());
		append(canonical, Double.toString(request.deliveryLat()));
		append(canonical, Double.toString(request.deliveryLng()));
		for (CreateOrderRequest.OrderItemRequest item : request.items()) {
			append(canonical, item.name());
			append(canonical, item.quantity().toString());
			append(canonical, item.unitPrice().stripTrailingZeros().toPlainString());
		}
		try {
			return HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is not available", exception);
		}
	}

	private void append(StringBuilder builder, String value) {
		builder.append(value.length()).append(':').append(value);
	}

	private OrderResponse toResponse(OrderRecord order) {
		return new OrderResponse(order.id(), order.status(), order.total());
	}

	private ApiException notFound(UUID orderId) {
		return new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
				"Order " + orderId + " was not found");
	}

	private ApiException forbidden() {
		return new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Access is denied");
	}

	public record CreatedOrder(OrderResponse order, boolean replay) {
	}
}
