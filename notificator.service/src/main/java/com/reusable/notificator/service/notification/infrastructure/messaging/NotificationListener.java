package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.UUID;

import com.reusable.notificator.service.notification.application.processing.NotificationProcessingException;
import com.reusable.notificator.service.notification.application.processing.NotificationProcessor;
import com.reusable.notificator.service.notification.application.processing.ProcessingOutcome;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
class NotificationListener {

	private final NotificationProcessor processor;
	private final RetryNotificationPublisher retryPublisher;

	NotificationListener(NotificationProcessor processor, RetryNotificationPublisher retryPublisher) {
		this.processor = processor;
		this.retryPublisher = retryPublisher;
	}

	@RabbitListener(id = "notificationListener", queues = "${notification.queue}")
	public void receive(NotificationMessage message) {
		var id = message.notificationId();
		try {
			ProcessingOutcome outcome = processor.process(id, message.retryCount());
			switch (outcome.result()) {
				case SENT, ALREADY_FINALIZED, ALREADY_PROCESSING -> { /* Returning lets the container ACK. */ }
				case RETRY_SCHEDULED, RETRY_PENDING -> publishRetry(id, outcome.retryCount());
				case FAILED -> throw new AmqpRejectAndDontRequeueException("Delivery failed for notification " + id);
				case NOT_FOUND -> throw new AmqpRejectAndDontRequeueException("Unknown notification " + id);
			}
		} catch (NotificationProcessingException failure) {
			throw new AmqpRejectAndDontRequeueException("Could not process notification " + id, failure);
		}
	}

	private void publishRetry(UUID id, int retryCount) {
		try {
			retryPublisher.publish(id, retryCount);
		} catch (RuntimeException failure) {
			throw new ImmediateRequeueAmqpException("Could not publish delayed retry for notification " + id, failure);
		}
	}
}
