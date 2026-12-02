package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.time.Duration;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.amqp.support.converter.MessageConverter;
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
			@Value("${notification.dead-letter-queue}") String deadLetterQueueName,
			@Value("${notification.retry.return-exchange}") String retryReturnExchangeName,
			@Value("${notification.retry.queues.first.name}") String firstRetryQueueName,
			@Value("${notification.retry.queues.first.duration}") Duration firstRetryDuration,
			@Value("${notification.retry.queues.second.name}") String secondRetryQueueName,
			@Value("${notification.retry.queues.second.duration}") Duration secondRetryDuration,
			@Value("${notification.retry.queues.third.name}") String thirdRetryQueueName,
			@Value("${notification.retry.queues.third.duration}") Duration thirdRetryDuration) {
		var deadLetterExchange = new DirectExchange(deadLetterExchangeName);
		Queue failedQueue = QueueBuilder.durable(deadLetterQueueName).build();
		Queue notificationQueue = QueueBuilder.durable(queueName)
				.deadLetterExchange(deadLetterExchange.getName())
				.deadLetterRoutingKey(failedQueue.getName())
				.build();
		var retryReturnExchange = new DirectExchange(retryReturnExchangeName);
		var firstRetryQueue = retryQueue(firstRetryQueueName, firstRetryDuration, retryReturnExchangeName, queueName);
		var secondRetryQueue = retryQueue(secondRetryQueueName, secondRetryDuration, retryReturnExchangeName, queueName);
		var thirdRetryQueue = retryQueue(thirdRetryQueueName, thirdRetryDuration, retryReturnExchangeName, queueName);

		return new Declarables(deadLetterExchange, failedQueue,
				BindingBuilder.bind(failedQueue).to(deadLetterExchange).with(failedQueue.getName()), notificationQueue,
				retryReturnExchange, BindingBuilder.bind(notificationQueue).to(retryReturnExchange).with(queueName),
				firstRetryQueue, secondRetryQueue, thirdRetryQueue);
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

	private Queue retryQueue(String queueName, Duration delay, String returnExchangeName, String returnRoutingKey) {
		long delayMillis = delay.toMillis();
		if (delayMillis <= 0 || delayMillis > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Retry queue delay must be between 1 ms and 2,147,483,647 ms.");
		}
		return QueueBuilder.durable(queueName)
				.withArgument("x-message-ttl", (int) delayMillis)
				.deadLetterExchange(returnExchangeName)
				.deadLetterRoutingKey(returnRoutingKey)
				.build();
	}

	@Bean
	JsonMapper notificationJsonMapper() {
		return JsonMapper.builder()
				.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
				.build();
	}

	@Bean
	JacksonJsonMessageConverter notificationMessageConverter(JsonMapper notificationJsonMapper) {
		return new JacksonJsonMessageConverter(notificationJsonMapper);
	}

	@Bean(defaultCandidate = false)
	MessageConverter intakeMessageConverter() {
		return new MessageConverter() {
			@Override
			public Object fromMessage(Message message) {
				return message.getBody();
			}

			@Override
			public Message toMessage(Object body, MessageProperties properties) {
				throw new MessageConversionException("The intake listener does not publish replies.");
			}
		};
	}
}
