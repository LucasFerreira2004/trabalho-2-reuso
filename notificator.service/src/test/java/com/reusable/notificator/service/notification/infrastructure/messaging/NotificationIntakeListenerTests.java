package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationUnconfirmedException;
import com.reusable.notificator.service.notification.application.submission.NotificationService;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.model.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NotificationIntakeListenerTests {

	private final JsonMapper json = JsonMapper.builder().build();
	private final NotificationService service = mock(NotificationService.class);
	private final NotificationRequestStore requests = mock(NotificationRequestStore.class);
	private final NotificationIntakeListener listener = new NotificationIntakeListener(service, requests, json);
	private final UUID requestId = UUID.randomUUID();
	private final SubmitNotificationRequest notification = new SubmitNotificationRequest(
			"intake-test", Channel.EMAIL, "reader@example.com", "Reminder", "Test");

	@Test
	void retriesAConfirmationTimeoutWithTheSameRequest() {
		doThrow(new NotificationPublicationUnconfirmedException("Timeout", null)).doNothing()
				.when(service).submit(requestId, notification);

		listener.receive(message());

		verify(service, times(2)).submit(requestId, notification);
		verifyNoInteractions(requests);
	}

	@Test
	void quarantinesARequestAfterThreeAttempts() {
		doThrow(new NotificationPublicationUnconfirmedException("Timeout", null))
				.when(service).submit(requestId, notification);
		var error = "Notification processing could not be confirmed.";
		when(requests.markFailed(requestId, error)).thenReturn(true);

		assertThatThrownBy(() -> listener.receive(message())).isInstanceOf(AmqpRejectAndDontRequeueException.class);

		verify(service, times(3)).submit(requestId, notification);
		verify(requests).markFailed(requestId, error);
	}

	@Test
	void rejectsMalformedPayloadBeforeProcessing() {
		var malformed = new Message("{\"requestId\":null}".getBytes(StandardCharsets.UTF_8));
		assertThatThrownBy(() -> listener.receive(malformed)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
		verifyNoInteractions(service, requests);
	}

	private Message message() {
		return new Message(json.writeValueAsBytes(new NotificationIntakeMessage(requestId, notification)));
	}
}
