package com.reusable.notificator.service.notification.application.processing;

import java.time.Instant;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.channel.NotificationDeliveryException;
import com.reusable.notificator.service.notification.application.channel.NotificationSender;
import com.reusable.notificator.service.notification.application.channel.NotificationSenderRegistry;
import com.reusable.notificator.service.notification.infrastructure.persistence.Notification;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.model.NotificationContent;
import com.reusable.notificator.service.notification.model.Status;
import io.github.resilience4j.retry.Retry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PersistedNotificationProcessor implements NotificationProcessor {

	private static final int MAX_RETRIES = 3;

	private final NotificationRepository repository;
	private final NotificationSenderRegistry registry;
	private final Retry retry;

	PersistedNotificationProcessor(NotificationRepository repository, NotificationSenderRegistry registry, Retry retry) {
		this.repository = repository;
		this.registry = registry;
		this.retry = retry;
	}

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public ProcessingOutcome process(UUID id, int retryCount) {
		try {
			if (repository.claim(id, retryCount) == 0) {
				return repository.findById(id).map(notification -> priorResult(notification, retryCount))
						.orElse(outcome(ProcessingResult.NOT_FOUND, retryCount));
			}
			var notification = repository.findById(id).orElseThrow();
			var sender = registry.find(notification.getChannel());
			if (sender.isEmpty() || !sender.get().isAvailable()) {
				return fail(id, retryCount, "No sender is available for this channel.");
			}
			try {
				var content = notification.getContent();
				retry.executeRunnable(() -> deliver(id, sender.get(), content));
			} catch (NotificationDeliveryException failure) {
				if (failure.isRetryable() && retryCount < MAX_RETRIES) {
					requireUpdated(repository.scheduleRetry(id, retryCount, failure.getMessage()));
					return outcome(ProcessingResult.RETRY_SCHEDULED, retryCount + 1);
				}
				return fail(id, retryCount, failure.getMessage());
			}
			requireUpdated(repository.finish(id, Status.SENT, null, Instant.now()));
			return outcome(ProcessingResult.SENT, retryCount);
		} catch (RuntimeException failure) {
			throw new NotificationProcessingException("Could not process notification " + id + ".", failure);
		}
	}

	private ProcessingOutcome priorResult(Notification notification, int retryCount) {
		var status = notification.getStatus();
		if (status == Status.RETRY_WAIT && notification.getRetryCount() > retryCount) {
			return outcome(ProcessingResult.RETRY_PENDING, notification.getRetryCount());
		}
		return switch (status) {
			case PROCESSING -> outcome(ProcessingResult.ALREADY_PROCESSING, retryCount);
			case RETRY_WAIT -> outcome(ProcessingResult.ALREADY_PROCESSING, retryCount);
			case SENT, FAILED -> outcome(ProcessingResult.ALREADY_FINALIZED, retryCount);
			case PENDING -> notification.getRetryCount() == retryCount
					? outcome(ProcessingResult.ALREADY_PROCESSING, retryCount)
					: outcome(ProcessingResult.NOT_FOUND, retryCount);
		};
	}

	private void deliver(UUID id, NotificationSender sender, NotificationContent content) {
		requireUpdated(repository.recordAttempt(id));
		sender.send(content);
	}

	private ProcessingOutcome fail(UUID id, int retryCount, String errorMessage) {
		requireUpdated(repository.finish(id, Status.FAILED, errorMessage, null));
		return outcome(ProcessingResult.FAILED, retryCount);
	}

	private ProcessingOutcome outcome(ProcessingResult result, int retryCount) {
		return new ProcessingOutcome(result, retryCount);
	}

	private void requireUpdated(int updated) {
		if (updated != 1) {
			throw new IllegalStateException("Processing claim was lost.");
		}
	}
}
