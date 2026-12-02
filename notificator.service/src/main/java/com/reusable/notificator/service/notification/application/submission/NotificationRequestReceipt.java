package com.reusable.notificator.service.notification.application.submission;

import java.time.Instant;
import java.util.UUID;

import com.reusable.notificator.service.notification.model.Status;

public record NotificationRequestReceipt(UUID requestId, State requestStatus, UUID notificationId,
		Status deliveryStatus, Integer attempts, String errorMessage, Instant createdAt) {

	public enum State {
		RECEIVED,
		QUEUED,
		ACCEPTED,
		REJECTED,
		FAILED
	}
}
