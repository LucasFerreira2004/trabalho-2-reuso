package com.reusable.notificator.service.notification.infrastructure.persistence;

import java.time.Instant;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "notification_requests")
public class NotificationRequest {

	@Id
	private UUID requestId;

	@Column(nullable = false, length = 64)
	private String payloadHash;

	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notification_id", unique = true)
	private Notification notification;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private State requestStatus;

	private String errorMessage;

	@Column(nullable = false)
	private Instant createdAt;

	protected NotificationRequest() {
	}

	UUID getRequestId() {
		return requestId;
	}

	String getPayloadHash() {
		return payloadHash;
	}

	Notification getNotification() {
		return notification;
	}

	void attachNotification(Notification notification) {
		this.notification = notification;
	}

	State getRequestStatus() {
		return requestStatus;
	}

	String getErrorMessage() {
		return errorMessage;
	}

	Instant getCreatedAt() {
		return createdAt;
	}
}
