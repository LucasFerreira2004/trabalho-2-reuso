package com.reusable.notificator.service.notification.infrastructure.persistence;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.NotificationContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class NotificationRequestStoreTests {

	private final UUID requestId = UUID.randomUUID();
	private UUID notificationId;

	@Autowired
	private NotificationRequestStore requests;

	@Autowired
	private NotificationRepository notifications;

	@Autowired
	private JdbcClient jdbc;

	@AfterEach
	void removeRequest() {
		jdbc.sql("DELETE FROM notification_requests WHERE request_id = :id").param("id", requestId).update();
		if (notificationId != null) {
			notifications.deleteById(notificationId);
		}
	}

	@Test
	void rejectsReusingTheIdWithDifferentContent() {
		var first = requests.register(requestId, request("First"));
		assertThat(first.requestStatus()).isEqualTo(State.RECEIVED);
		assertThat(requests.register(requestId, request("First"))).isEqualTo(first);
		assertThatThrownBy(() -> requests.register(requestId, request("Second")))
				.isInstanceOf(NotificationRequestStore.RequestConflict.class);
	}

	@Test
	void concurrentPreparationsShareOneNotificationAndLateConfirmDoesNotRegressState() {
		requests.register(requestId, request("Reminder"));
		requests.markQueued(requestId);
		var saves = new AtomicInteger();
		var first = CompletableFuture.supplyAsync(() -> prepare(saves));
		var second = CompletableFuture.supplyAsync(() -> prepare(saves));
		notificationId = first.join();
		assertThat(second.join()).isEqualTo(notificationId);
		assertThat(saves).hasValue(1);
		assertThat(notifications.findById(notificationId)).isPresent();
		requests.markAccepted(requestId);
		requests.markQueued(requestId);
		assertThat(requests.find(requestId).orElseThrow().requestStatus()).isEqualTo(State.ACCEPTED);
	}

	private UUID prepare(AtomicInteger saves) {
		return requests.prepareNotification(requestId, () -> {
			saves.incrementAndGet();
			return new Notification("store-test", Channel.EMAIL,
					new NotificationContent("reader@example.com", "Reminder", "Test"));
		}).orElseThrow();
	}

	private SubmitNotificationRequest request(String message) {
		return new SubmitNotificationRequest("store-test", Channel.EMAIL, "reader@example.com", "Reminder", message);
	}
}
