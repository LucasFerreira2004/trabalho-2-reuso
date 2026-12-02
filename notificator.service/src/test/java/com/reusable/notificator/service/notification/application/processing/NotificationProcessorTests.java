package com.reusable.notificator.service.notification.application.processing;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.channel.NotificationDeliveryException;
import com.reusable.notificator.service.notification.application.channel.NotificationSender;
import com.reusable.notificator.service.notification.application.channel.NotificationSenderRegistry;
import com.reusable.notificator.service.notification.infrastructure.persistence.Notification;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.infrastructure.resilience.NotificationRetryConfiguration;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.NotificationContent;
import com.reusable.notificator.service.notification.model.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationProcessorTests {

	private final UUID id = UUID.randomUUID();
	private final NotificationContent content = new NotificationContent("reader@example.com", "Reminder", "Test.");
	private final Notification notification = new Notification("test", Channel.EMAIL, content);
	private final NotificationRepository repository = mock(NotificationRepository.class);
	private final NotificationSender sender = mock(NotificationSender.class);
	private NotificationProcessor processor;

	@BeforeEach
	void setUp() {
		when(sender.channel()).thenReturn(Channel.EMAIL);
		when(sender.isAvailable()).thenReturn(true);
		processor = new PersistedNotificationProcessor(repository, new NotificationSenderRegistry(List.of(sender)),
				new NotificationRetryConfiguration().notificationRetry());
	}

	@Test
	void sendsAndPersistsTheSuccessfulOutcome() {
		prepareClaim();
		when(repository.finish(eq(id), eq(Status.SENT), isNull(), any(Instant.class))).thenReturn(1);

		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.SENT);
		verify(repository).recordAttempt(id);
		verify(sender).send(content);
	}

	@Test
	void recordsProviderFailureSeparatelyFromInfrastructureErrors() {
		prepareClaim();
		doThrow(new NotificationDeliveryException("SMTP rejected the email.", false)).when(sender).send(content);
		when(repository.finish(id, Status.FAILED, "SMTP rejected the email.", null)).thenReturn(1);

		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.FAILED);
		verify(repository).recordAttempt(id);
		verify(sender).send(content);
	}

	@Test
	void persistsEachAttemptAndSucceedsOnTheThirdCall() {
		prepareClaim();
		doThrow(new NotificationDeliveryException("Temporary error.", true))
				.doThrow(new NotificationDeliveryException("Temporary error.", true))
				.doNothing().when(sender).send(content);
		when(repository.finish(eq(id), eq(Status.SENT), isNull(), any(Instant.class))).thenReturn(1);

		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.SENT);
		verify(repository, times(3)).recordAttempt(id);
		verify(sender, times(3)).send(content);
	}

	@Test
	void stopsAfterThreeTransientFailures() {
		prepareClaim();
		doThrow(new NotificationDeliveryException("Temporary error.", true)).when(sender).send(content);
		when(repository.scheduleRetry(id, 0, "Temporary error.")).thenReturn(1);

		assertThat(processor.process(id, 0)).isEqualTo(new ProcessingOutcome(ProcessingResult.RETRY_SCHEDULED, 1));
		verify(repository, times(3)).recordAttempt(id);
		verify(sender, times(3)).send(content);
		verify(repository).scheduleRetry(id, 0, "Temporary error.");
	}

	@Test
	void skipsRetryWhenTheProviderDelayExceedsTheBudget() {
		prepareClaim();
		doThrow(new NotificationDeliveryException("Rate limit reached.", true, Duration.ofSeconds(5)))
				.when(sender).send(content);
		when(repository.scheduleRetry(id, 0, "Rate limit reached.")).thenReturn(1);

		assertThat(processor.process(id, 0)).isEqualTo(new ProcessingOutcome(ProcessingResult.RETRY_SCHEDULED, 1));
		verify(repository).recordAttempt(id);
		verify(sender).send(content);
	}

	@Test
	void sendsTheFailureAfterTheThirdDelayedRetryToFinalFailure() {
		var thirdRetry = mock(Notification.class);
		when(repository.claim(id, 3)).thenReturn(1);
		when(repository.findById(id)).thenReturn(Optional.of(thirdRetry));
		when(thirdRetry.getChannel()).thenReturn(Channel.EMAIL);
		when(thirdRetry.getContent()).thenReturn(content);
		when(sender.isAvailable()).thenReturn(true);
		when(repository.recordAttempt(id)).thenReturn(1);
		doThrow(new NotificationDeliveryException("Temporary error.", true)).when(sender).send(content);
		when(repository.finish(id, Status.FAILED, "Temporary error.", null)).thenReturn(1);

		assertThat(processor.process(id, 3)).isEqualTo(new ProcessingOutcome(ProcessingResult.FAILED, 3));
		verify(repository, never()).scheduleRetry(id, 3, "Temporary error.");
	}

	@Test
	void republishesAStoredRetryWhenAnOldDeliveryIsRedelivered() {
		var retryWaiting = mock(Notification.class);
		when(repository.findById(id)).thenReturn(Optional.of(retryWaiting));
		when(retryWaiting.getStatus()).thenReturn(Status.RETRY_WAIT);
		when(retryWaiting.getRetryCount()).thenReturn(2);

		assertThat(processor.process(id, 0)).isEqualTo(new ProcessingOutcome(ProcessingResult.RETRY_PENDING, 2));
		verify(repository, never()).recordAttempt(any());
		verify(sender, never()).send(any());
	}

	@Test
	void skipsFinalizedAndProcessingDeliveries() {
		var alreadyProcessed = mock(Notification.class);
		when(alreadyProcessed.getStatus()).thenReturn(Status.SENT, Status.PROCESSING);
		when(repository.findById(id)).thenReturn(Optional.of(alreadyProcessed));

		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.ALREADY_FINALIZED);
		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.ALREADY_PROCESSING);
		verify(sender, never()).send(any());
		verify(repository, never()).recordAttempt(any());
	}

	@Test
	void distinguishesMissingIdsAndInfrastructureFailures() {
		assertThat(processor.process(id, 0).result()).isEqualTo(ProcessingResult.NOT_FOUND);
		when(repository.claim(id, 0)).thenThrow(new IllegalStateException("Database unavailable"));

		assertThatThrownBy(() -> processor.process(id, 0)).isInstanceOf(NotificationProcessingException.class);
		verify(sender, never()).send(any());
	}

	private void prepareClaim() {
		when(repository.claim(id, 0)).thenReturn(1);
		when(repository.findById(id)).thenReturn(Optional.of(notification));
		when(repository.recordAttempt(id)).thenReturn(1);
	}
}
