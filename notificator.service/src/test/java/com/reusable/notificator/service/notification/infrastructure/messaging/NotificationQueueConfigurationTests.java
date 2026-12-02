package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationQueueConfigurationTests {

	@Test
	void declaresInputDeliveryDeadLetterAndThreeDelayedRetryQueues() {
		var configuration = new NotificationQueueConfiguration();
		Declarables deliveryQueues = configuration.notificationQueues("notifications", "notifications.dlx", "notifications.dlq",
				"notifications.retry.return", "retry.15m", Duration.ofMinutes(15), "retry.1h", Duration.ofHours(1),
				"retry.4h", Duration.ofHours(4));
		Declarables intakeQueues = configuration.notificationIntakeQueues("intake", "intake.dlx", "intake.dlq");
		var queues = java.util.stream.Stream.concat(deliveryQueues.getDeclarables().stream(), intakeQueues.getDeclarables().stream())
				.filter(Queue.class::isInstance).map(Queue.class::cast).toList();

		assertThat(queues).extracting(Queue::getName).containsExactlyInAnyOrder("notifications", "notifications.dlq",
				"retry.15m", "retry.1h", "retry.4h", "intake", "intake.dlq");
		assertThat(queue(queues, "retry.15m").getArguments())
				.containsEntry("x-message-ttl", 15 * 60 * 1000)
				.containsEntry("x-dead-letter-exchange", "notifications.retry.return")
				.containsEntry("x-dead-letter-routing-key", "notifications");
		assertThat(queue(queues, "retry.1h").getArguments()).containsEntry("x-message-ttl", 60 * 60 * 1000);
		assertThat(queue(queues, "retry.4h").getArguments()).containsEntry("x-message-ttl", 4 * 60 * 60 * 1000);
		assertThat(queues).allSatisfy(queue -> assertThat(queue.isDurable()).isTrue());
	}

	private Queue queue(List<Queue> queues, String name) {
		return queues.stream().filter(queue -> queue.getName().equals(name)).findFirst().orElseThrow();
	}
}