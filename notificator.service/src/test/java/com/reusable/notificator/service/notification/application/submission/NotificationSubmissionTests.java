package com.reusable.notificator.service.notification.application.submission;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class NotificationSubmissionTests {

	private final UUID requestId = UUID.randomUUID();

	@Autowired
	private NotificationService service;

	@Autowired
	private NotificationRepository notifications;

	@Autowired
	private NotificationRequestStore requests;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private NotificationPublisher publisher;

	@AfterEach
	void removeRequest() {
		var notificationId = requests.find(requestId).map(NotificationRequestReceipt::notificationId);
		jdbc.sql("DELETE FROM notification_requests WHERE request_id = :id").param("id", requestId).update();
		notificationId.ifPresent(notifications::deleteById);
	}

	@Test
	void commitsPendingAndLinksItBeforePublishing() {
		doAnswer(call -> {
			UUID id = call.getArgument(0);
			var receipt = CompletableFuture.supplyAsync(() -> requests.find(requestId)).join().orElseThrow();
			assertThat(receipt.notificationId()).isEqualTo(id);
			assertThat(receipt.deliveryStatus()).isEqualTo(Status.PENDING);
			assertThat(receipt.requestStatus()).isEqualTo(State.QUEUED);
			return null;
		}).when(publisher).publish(any());

		service.submit(requestId, request("reader@example.com"));
		service.submit(requestId, request("reader@example.com"));

		var receipt = requests.find(requestId).orElseThrow();
		assertThat(receipt.requestStatus()).isEqualTo(State.ACCEPTED);
		verify(publisher).publish(receipt.notificationId());
	}

	@Test
	void resumesPublicationWithTheSameIdAfterFailure() {
		doThrow(new NotificationPublicationException("Broker detail")).doNothing().when(publisher).publish(any());
		var notification = request("reader@example.com");

		assertThatThrownBy(() -> service.submit(requestId, notification))
				.isInstanceOf(NotificationPublicationException.class);
		var before = requests.find(requestId).orElseThrow();
		assertThat(before.requestStatus()).isEqualTo(State.QUEUED);
		assertThat(before.deliveryStatus()).isEqualTo(Status.PENDING);
		assertThat(before.attempts()).isZero();

		service.submit(requestId, notification);

		var after = requests.find(requestId).orElseThrow();
		assertThat(after.requestStatus()).isEqualTo(State.ACCEPTED);
		assertThat(after.notificationId()).isEqualTo(before.notificationId());
		verify(publisher, times(2)).publish(before.notificationId());
	}

	@Test
	void invalidRequestsReachNeitherNotificationCreationNorPublisher() {
		assertThatThrownBy(() -> service.submit(requestId, request("invalid")))
				.isInstanceOf(NotificationService.InvalidRequest.class);
		assertThat(requests.find(requestId).orElseThrow().notificationId()).isNull();
		verifyNoInteractions(publisher);
	}

	private SubmitNotificationRequest request(String address) {
		return new SubmitNotificationRequest("integration-test", Channel.EMAIL, address, "Reminder", "Test message.");
	}
}
