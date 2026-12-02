package com.reusable.notificator.service.notification.infrastructure.messaging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("gateway")
public class NotificationIntakePublisher {

	private final ConfirmedRabbitPublisher publisher;
	private final String queue;

	NotificationIntakePublisher(ConfirmedRabbitPublisher publisher, @Value("${notification.intake.queue}") String queue) {
		this.publisher = publisher;
		this.queue = queue;
	}

	public void publish(NotificationIntakeMessage request) {
		publisher.publish(queue, request);
	}
}
