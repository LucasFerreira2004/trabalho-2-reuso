package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublicationUnconfirmedException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublisher;
import org.springframework.amqp.AmqpAuthenticationException;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!core-demo")
class RabbitNotificationPublisher implements NotificationPublisher {

	private final RabbitTemplate rabbitTemplate;
	private final String queue;
	private final long confirmTimeoutMs;

	RabbitNotificationPublisher(RabbitTemplate rabbitTemplate, @Value("${notification.queue}") String queue,
			@Value("${notification.publish-confirm-timeout-ms}") long confirmTimeoutMs) {
		this.rabbitTemplate = rabbitTemplate;
		this.queue = queue;
		this.confirmTimeoutMs = confirmTimeoutMs;
	}

	@Override
	public void publish(UUID id) {
		var correlation = new CorrelationData();
		try {
			rabbitTemplate.convertAndSend("", queue, new NotificationMessage(id), message -> {
				message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
				return message;
			}, correlation);
		} catch (AmqpConnectException | AmqpAuthenticationException | MessageConversionException failure) {
			throw new NotificationPublicationException("Notification could not be published.", failure);
		} catch (AmqpException failure) {
			throw unconfirmed(failure);
		}

		var confirm = awaitConfirmation(correlation);
		// Spring populates a mandatory return before completing the confirmation future.
		if (correlation.getReturned() != null) {
			throw new NotificationPublicationException("RabbitMQ could not route the notification.");
		}
		if (!confirm.ack()) {
			// A channel shutdown can synthesize a nack with a reason while a confirm is in flight.
			if (confirm.reason() != null) {
				throw unconfirmed(null);
			}
			throw new NotificationPublicationException("RabbitMQ rejected the notification.");
		}
	}

	private CorrelationData.Confirm awaitConfirmation(CorrelationData correlation) {
		try {
			return correlation.getFuture().get(confirmTimeoutMs, TimeUnit.MILLISECONDS);
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw unconfirmed(failure);
		} catch (ExecutionException | TimeoutException failure) {
			throw unconfirmed(failure);
		}
	}

	private NotificationPublicationUnconfirmedException unconfirmed(Throwable cause) {
		return new NotificationPublicationUnconfirmedException("RabbitMQ publication could not be confirmed.", cause);
	}
}
