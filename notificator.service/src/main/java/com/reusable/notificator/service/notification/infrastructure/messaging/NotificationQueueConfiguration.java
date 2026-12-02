package com.reusable.notificator.service.notification.infrastructure.messaging;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class NotificationQueueConfiguration {

	@Bean
	Declarables notificationQueues(@Value("${notification.queue}") String queueName,
			@Value("${notification.dead-letter-exchange}") String deadLetterExchangeName,
			@Value("${notification.dead-letter-queue}") String deadLetterQueueName) {
		return deadLetteredQueue(queueName, deadLetterExchangeName, deadLetterQueueName);
	}

	@Bean
	Declarables notificationIntakeQueues(@Value("${notification.intake.queue}") String queueName,
			@Value("${notification.intake.dead-letter-exchange}") String deadLetterExchangeName,
			@Value("${notification.intake.dead-letter-queue}") String deadLetterQueueName) {
		return deadLetteredQueue(queueName, deadLetterExchangeName, deadLetterQueueName);
	}

	private Declarables deadLetteredQueue(String queueName, String deadLetterExchangeName, String deadLetterQueueName) {
		var deadLetterExchange = new DirectExchange(deadLetterExchangeName);
		Queue failedQueue = QueueBuilder.durable(deadLetterQueueName).build();
		Queue notificationQueue = QueueBuilder.durable(queueName)
				.deadLetterExchange(deadLetterExchange.getName())
				.deadLetterRoutingKey(failedQueue.getName())
				.build();

		return new Declarables(deadLetterExchange, failedQueue,
				BindingBuilder.bind(failedQueue).to(deadLetterExchange).with(failedQueue.getName()), notificationQueue);
	}

	@Bean
	JacksonJsonMessageConverter notificationMessageConverter() {
		JsonMapper mapper = JsonMapper.builder()
				.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
				.build();
		return new JacksonJsonMessageConverter(mapper);
	}
}
