package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!core-demo & !gateway")
class RabbitNotificationPublisher implements NotificationPublisher {

	private final ConfirmedRabbitPublisher publisher;
	private final String queue;

	RabbitNotificationPublisher(ConfirmedRabbitPublisher publisher, @Value("${notification.queue}") String queue) {
		this.publisher = publisher;
		this.queue = queue;
	}

	@Override
	public void publish(UUID id) {
		publisher.publish(queue, new NotificationMessage(id));
	}
}
