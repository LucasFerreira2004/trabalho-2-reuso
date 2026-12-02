package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.Objects;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;

public record NotificationIntakeMessage(UUID requestId, SubmitNotificationRequest notification) {

	public NotificationIntakeMessage {
		Objects.requireNonNull(requestId, "requestId is required");
		Objects.requireNonNull(notification, "notification is required");
	}
}
