package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RetryNotificationPublisher {

	private final ConfirmedRabbitPublisher publisher;
	private final String firstRetryQueue;
	private final String secondRetryQueue;
	private final String thirdRetryQueue;

	RetryNotificationPublisher(ConfirmedRabbitPublisher publisher,
			@Value("${notification.retry.queues.first.name}") String firstRetryQueue,
			@Value("${notification.retry.queues.second.name}") String secondRetryQueue,
			@Value("${notification.retry.queues.third.name}") String thirdRetryQueue) {
		this.publisher = publisher;
		this.firstRetryQueue = firstRetryQueue;
		this.secondRetryQueue = secondRetryQueue;
		this.thirdRetryQueue = thirdRetryQueue;
	}

	void publish(UUID id, int retryCount) {
		String queue = switch (retryCount) {
			case 1 -> firstRetryQueue;
			case 2 -> secondRetryQueue;
			case 3 -> thirdRetryQueue;
			default -> throw new IllegalArgumentException("Retry count must be between 1 and 3.");
		};
		publisher.publish(queue, new NotificationMessage(id, retryCount));
	}
}