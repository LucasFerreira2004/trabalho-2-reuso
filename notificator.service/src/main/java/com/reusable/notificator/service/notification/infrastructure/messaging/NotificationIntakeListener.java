package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.time.Duration;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublicationUnconfirmedException;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.NotificationService;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore.RequestConflict;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("!gateway")
class NotificationIntakeListener {

	private static final Logger logger = LoggerFactory.getLogger(NotificationIntakeListener.class);
	private static final int MAX_MESSAGE_BYTES = 64 * 1024;

	private final NotificationService service;
	private final NotificationRequestStore requests;
	private final ObjectReader reader;
	private final Retry retry = Retry.of("notification-intake", RetryConfig.custom()
			.maxAttempts(3)
			.waitDuration(Duration.ofMillis(250))
			.retryExceptions(DataAccessException.class, TransactionException.class,
					NotificationPublicationException.class, NotificationPublicationUnconfirmedException.class)
			.build());

	NotificationIntakeListener(NotificationService service, NotificationRequestStore requests, JsonMapper json) {
		this.service = service;
		this.requests = requests;
		this.reader = json.readerFor(NotificationIntakeMessage.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
	}

	@RabbitListener(id = "notificationIntakeListener", queues = "${notification.intake.queue}",
			messageConverter = "intakeMessageConverter")
	public void receive(Message message) {
		var intake = decode(message);
		try {
			retry.executeRunnable(() -> submit(intake));
		} catch (RequestConflict failure) {
			throw new AmqpRejectAndDontRequeueException("Conflicting notification request " + intake.requestId());
		} catch (AmqpRejectAndDontRequeueException rejection) {
			throw rejection;
		} catch (RuntimeException failure) {
			fail(intake.requestId(), failure);
		}
	}

	private NotificationIntakeMessage decode(Message message) {
		if (message.getBody().length > MAX_MESSAGE_BYTES) {
			throw new AmqpRejectAndDontRequeueException("Notification intake message is too large.");
		}
		try {
			NotificationIntakeMessage intake = reader.readValue(message.getBody());
			if (intake != null) {
				return intake;
			}
		} catch (JacksonException failure) {
			// Do not include the request body in the rejection.
		}
		throw new AmqpRejectAndDontRequeueException("Invalid notification intake message.");
	}

	private void submit(NotificationIntakeMessage intake) {
		try {
			service.submit(intake.requestId(), intake.notification());
		} catch (NotificationService.InvalidRequest | NotificationService.ChannelUnavailable rejection) {
			if (requests.markRejected(intake.requestId(), rejection.getMessage())) {
				throw new AmqpRejectAndDontRequeueException("Rejected notification request " + intake.requestId());
			}
		}
	}

	private void fail(UUID requestId, RuntimeException failure) {
		logger.warn("Could not process notification request {} ({})", requestId, failure.getClass().getSimpleName());
		try {
			if (!requests.markFailed(requestId, "Notification processing could not be confirmed.")
					&& requests.find(requestId).filter(receipt -> receipt.requestStatus() == State.ACCEPTED).isPresent()) {
				return;
			}
		} catch (DataAccessException | TransactionException unavailable) {
			logger.warn("Could not save failure for notification request {}", requestId);
		}
		throw new AmqpRejectAndDontRequeueException("Failed notification request " + requestId);
	}
}
