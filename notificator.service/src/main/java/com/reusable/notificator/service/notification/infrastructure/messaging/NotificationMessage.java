package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload shared by the publisher and the listener. The ID refers to a persisted notification.
 */
public record NotificationMessage(UUID notificationId, Integer retryCount) {

	public NotificationMessage {
		Objects.requireNonNull(notificationId, "notificationId is required");
		retryCount = Objects.requireNonNullElse(retryCount, 0);
		if (retryCount < 0) {
			throw new IllegalArgumentException("retryCount must not be negative.");
		}
	}

	public NotificationMessage(UUID notificationId) {
		this(notificationId, 0);
	}
}
