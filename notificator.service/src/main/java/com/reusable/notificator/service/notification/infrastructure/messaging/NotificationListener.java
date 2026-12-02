package com.reusable.notificator.service.notification.infrastructure.messaging;

import com.reusable.notificator.service.notification.application.processing.NotificationProcessingException;
import com.reusable.notificator.service.notification.application.processing.NotificationProcessor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!core-demo & !gateway")
class NotificationListener {

	private final NotificationProcessor processor;

	NotificationListener(NotificationProcessor processor) {
		this.processor = processor;
	}

	@RabbitListener(id = "notificationListener", queues = "${notification.queue}")
	public void receive(NotificationMessage message) {
		var id = message.notificationId();
		try {
			switch (processor.process(id)) {
				case SENT, ALREADY_FINALIZED, ALREADY_PROCESSING -> { /* Returning lets the container ACK. */ }
				case FAILED -> throw new AmqpRejectAndDontRequeueException("Delivery failed for notification " + id);
				case NOT_FOUND -> throw new AmqpRejectAndDontRequeueException("Unknown notification " + id);
			}
		} catch (NotificationProcessingException failure) {
			throw new AmqpRejectAndDontRequeueException("Could not process notification " + id, failure);
		}
	}
}
