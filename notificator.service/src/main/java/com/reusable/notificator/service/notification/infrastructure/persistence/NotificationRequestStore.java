package com.reusable.notificator.service.notification.infrastructure.persistence;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.model.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class NotificationRequestStore {

	private final JdbcClient jdbc;
	private final NotificationRepository notifications;
	private final TransactionTemplate transaction;
	private final JsonMapper json;

	NotificationRequestStore(JdbcClient jdbc, NotificationRepository notifications,
			PlatformTransactionManager transactions, JsonMapper json) {
		this.jdbc = jdbc;
		this.notifications = notifications;
		this.transaction = new TransactionTemplate(transactions);
		this.json = json;
	}

	public NotificationRequestReceipt register(UUID requestId, SubmitNotificationRequest request) {
		var hash = fingerprint(request);
		jdbc.sql("""
				INSERT INTO notification_requests (request_id, payload_hash, request_status)
				VALUES (:id, :hash, 'RECEIVED') ON CONFLICT (request_id) DO NOTHING
				""").param("id", requestId).param("hash", hash).update();
		var registered = findRegistered(requestId).orElseThrow();
		if (!registered.hash().equals(hash)) {
			throw new RequestConflict();
		}
		return registered.receipt();
	}

	public Optional<NotificationRequestReceipt> find(UUID requestId) {
		return findRegistered(requestId).map(RegisteredRequest::receipt);
	}

	public void markQueued(UUID requestId) {
		jdbc.sql("""
				UPDATE notification_requests SET request_status = 'QUEUED'
				WHERE request_id = :id AND request_status = 'RECEIVED'
				""").param("id", requestId).update();
	}

	public Optional<UUID> prepareNotification(UUID requestId, Supplier<Notification> create) {
		return transaction.execute(ignored -> {
			var request = jdbc.sql("""
					SELECT notification_id, request_status FROM notification_requests WHERE request_id = :id FOR UPDATE
					""").param("id", requestId).query((row, number) -> new Submission(
					row.getObject("notification_id", UUID.class), State.valueOf(row.getString("request_status"))))
					.single();
			if (request.state() != State.QUEUED) {
				return Optional.empty();
			}
			if (request.notificationId() != null) {
				return Optional.of(request.notificationId());
			}
			var notificationId = notifications.saveAndFlush(create.get()).getId();
			jdbc.sql("UPDATE notification_requests SET notification_id = :notification WHERE request_id = :id")
					.param("notification", notificationId).param("id", requestId).update();
			return Optional.of(notificationId);
		});
	}

	public void markAccepted(UUID requestId) {
		jdbc.sql("""
				UPDATE notification_requests SET request_status = 'ACCEPTED', error_message = NULL
				WHERE request_id = :id AND request_status IN ('QUEUED', 'FAILED')
				""").param("id", requestId).update();
	}

	public boolean markRejected(UUID requestId, String reason) {
		return jdbc.sql("""
				UPDATE notification_requests SET request_status = 'REJECTED', error_message = :reason
				WHERE request_id = :id AND request_status = 'QUEUED' AND notification_id IS NULL
				""").param("id", requestId).param("reason", reason).update() == 1;
	}

	public boolean markFailed(UUID requestId, String reason) {
		return jdbc.sql("""
				UPDATE notification_requests SET request_status = 'FAILED', error_message = :reason
				WHERE request_id = :id AND request_status IN ('RECEIVED', 'QUEUED')
				AND (
				    notification_id IS NULL OR EXISTS (
				        SELECT 1 FROM notifications WHERE id = notification_id AND status = 'PENDING'
				    )
				)
				""").param("id", requestId).param("reason", reason).update() == 1;
	}

	private Optional<RegisteredRequest> findRegistered(UUID requestId) {
		return jdbc.sql("""
				SELECT r.payload_hash, r.notification_id, r.created_at, n.status AS delivery_status, n.attempts,
				       CASE WHEN n.status <> 'PENDING' THEN 'ACCEPTED' ELSE r.request_status END AS request_status,
				       CASE WHEN n.status <> 'PENDING' THEN n.error_message ELSE r.error_message END AS error_message
				FROM notification_requests r LEFT JOIN notifications n ON n.id = r.notification_id
				WHERE r.request_id = :id
				""").param("id", requestId).query((row, number) -> {
			var delivery = row.getString("delivery_status");
			var receipt = new NotificationRequestReceipt(requestId, State.valueOf(row.getString("request_status")),
					row.getObject("notification_id", UUID.class), delivery == null ? null : Status.valueOf(delivery),
					row.getObject("attempts", Integer.class), row.getString("error_message"),
					row.getObject("created_at", OffsetDateTime.class).toInstant());
			return new RegisteredRequest(row.getString("payload_hash"), receipt);
		}).optional();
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

	private record RegisteredRequest(String hash, NotificationRequestReceipt receipt) {
	}

	private record Submission(UUID notificationId, State state) {
	}
}
