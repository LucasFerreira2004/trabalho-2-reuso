package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.processing.NotificationProcessingException;
import com.reusable.notificator.service.notification.application.processing.NotificationProcessor;
import com.reusable.notificator.service.notification.application.processing.ProcessingOutcome;
import com.reusable.notificator.service.notification.application.processing.ProcessingResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.listener.ListenerExecutionFailedException;
import org.springframework.amqp.rabbit.listener.AbstractMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = NotificationListenerTests.ListenerTestConfiguration.class,
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class NotificationListenerTests {

	@Configuration(proxyBeanMethods = false)
	@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
	@Import({NotificationQueueConfiguration.class, NotificationListener.class})
	static class ListenerTestConfiguration {
	}

	@Autowired
	private RabbitListenerEndpointRegistry listenerRegistry;

	@MockitoBean
	private NotificationProcessor processor;

	@MockitoBean
	private RetryNotificationPublisher retryPublisher;

	private final UUID id = UUID.randomUUID();

	@ParameterizedTest
	@EnumSource(value = ProcessingResult.class, names = {"SENT", "ALREADY_FINALIZED", "ALREADY_PROCESSING"})
	void acknowledgesSuccessfulOrDuplicateDelivery(ProcessingResult result) throws Exception {
		when(processor.process(id, 0)).thenReturn(new ProcessingOutcome(result, 0));

		receive("{\"notificationId\":\"" + id + "\"}");

		verify(processor).process(id, 0);
	}

	@ParameterizedTest
	@EnumSource(value = ProcessingResult.class, names = {"FAILED", "NOT_FOUND"})
	void rejectsFailedOrUnknownNotificationWithoutRequeue(ProcessingResult result) {
		when(processor.process(id, 0)).thenReturn(new ProcessingOutcome(result, 0));

		assertThatThrownBy(() -> receive("{\"notificationId\":\"" + id + "\"}"))
				.isInstanceOf(ListenerExecutionFailedException.class)
				.hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
	}

	@Test
	void rejectsInfrastructureFailureWithoutRequeue() {
		when(processor.process(id, 0)).thenThrow(new NotificationProcessingException("Database failure", null));

		assertThatThrownBy(() -> receive("{\"notificationId\":\"" + id + "\"}"))
				.isInstanceOf(ListenerExecutionFailedException.class)
				.hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
	}

	@Test
	void publishesATemporaryFailureToItsRetryQueueBeforeAcknowledging() throws Exception {
		when(processor.process(id, 0)).thenReturn(new ProcessingOutcome(ProcessingResult.RETRY_SCHEDULED, 1));

		receive("{\"notificationId\":\"" + id + "\"}");

		verify(retryPublisher).publish(id, 1);
	}

	@Test
	void requeuesWhenPublishingTheDelayedRetryFails() {
		when(processor.process(id, 0)).thenReturn(new ProcessingOutcome(ProcessingResult.RETRY_SCHEDULED, 1));
		org.mockito.Mockito.doThrow(new IllegalStateException("RabbitMQ unavailable"))
				.when(retryPublisher).publish(id, 1);

		assertThatThrownBy(() -> receive("{\"notificationId\":\"" + id + "\"}"))
				.isInstanceOf(ListenerExecutionFailedException.class)
				.hasCauseInstanceOf(ImmediateRequeueAmqpException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {"{", "{}", "{\"notificationId\":null}", "{\"notificationId\":\"invalid\"}",
			"{\"notificationId\":\"c45b9050-b7f0-4ce8-a408-903d17e457f3\"} {}"})
	void rejectsMalformedMessagesBeforeProcessing(String payload) {
		assertThatThrownBy(() -> receive(payload)).isInstanceOf(ListenerExecutionFailedException.class);
		verifyNoInteractions(processor);
	}

	private void receive(String payload) throws Exception {
		var container = (AbstractMessageListenerContainer) listenerRegistry.getListenerContainer("notificationListener");
		var listener = (ChannelAwareMessageListener) container.getMessageListener();
		listener.onMessage(MessageBuilder.withBody(payload.getBytes(StandardCharsets.UTF_8))
				.setContentType(MessageProperties.CONTENT_TYPE_JSON).build(), null);
	}
}
