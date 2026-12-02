package com.reusable.notificator.service.notification.infrastructure.persistence;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.model.Status;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class NotificationRequestStore {

	private final NotificationRequestRepository requests;
	private final NotificationRepository notifications;
	private final JsonMapper json;

	NotificationRequestStore(NotificationRequestRepository requests, NotificationRepository notifications, JsonMapper json) {
		this.requests = requests;
		this.notifications = notifications;
		this.json = json;
	}

	@Transactional
	public NotificationRequestReceipt register(UUID requestId, SubmitNotificationRequest request) {
		var hash = fingerprint(request);
		requests.insertIfAbsent(requestId, hash);
		var registered = requests.findWithNotification(requestId).orElseThrow();
		if (!registered.getPayloadHash().equals(hash)) {
			throw new RequestConflict();
		}
		return receipt(registered);
	}

	public Optional<NotificationRequestReceipt> find(UUID requestId) {
		return requests.findWithNotification(requestId).map(this::receipt);
	}

	public void markQueued(UUID requestId) {
		requests.markQueued(requestId);
	}

	@Transactional
	public Optional<UUID> prepareNotification(UUID requestId, Supplier<Notification> create) {
		var request = requests.findForUpdate(requestId).orElseThrow(() -> new EmptyResultDataAccessException(1));
		if (request.getRequestStatus() != State.QUEUED) {
			return Optional.empty();
		}
		var notification = request.getNotification();
		if (notification == null) {
			notification = notifications.saveAndFlush(create.get());
			request.attachNotification(notification);
		}
		return Optional.of(notification.getId());
	}

	public void markAccepted(UUID requestId) {
		requests.markAccepted(requestId);
	}

	public boolean markRejected(UUID requestId, String reason) {
		return requests.markRejected(requestId, reason) == 1;
	}

	public boolean markFailed(UUID requestId, String reason) {
		return requests.markFailed(requestId, reason) == 1;
	}

	private NotificationRequestReceipt receipt(NotificationRequest request) {
		var notification = request.getNotification();
		if (notification == null) {
			return new NotificationRequestReceipt(request.getRequestId(), request.getRequestStatus(), null, null,
					null, request.getErrorMessage(), request.getCreatedAt());
		}

		var deliveryStatus = notification.getStatus();
		boolean deliveryStarted = deliveryStatus != Status.PENDING;
		return new NotificationRequestReceipt(request.getRequestId(),
				deliveryStarted ? State.ACCEPTED : request.getRequestStatus(), notification.getId(),
				deliveryStatus, notification.getAttempts(),
				deliveryStarted ? notification.getErrorMessage() : request.getErrorMessage(), request.getCreatedAt());
	}

	private String fingerprint(SubmitNotificationRequest request) {
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(json.writeValueAsBytes(request)));
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException("SHA-256 is unavailable.", failure);
		}
	}

	public static class RequestConflict extends RuntimeException {
		RequestConflict() {
			super("This request ID is already associated with a different notification.");
		}
	}
}
