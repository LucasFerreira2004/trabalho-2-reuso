package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.util.UUID;
import java.util.function.Consumer;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublicationUnconfirmedException;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class RabbitNotificationPublisherTests {

	private static final String QUEUE = "notifications.queue";
	private final UUID id = UUID.randomUUID();
	private final RabbitTemplate template = mock(RabbitTemplate.class);
	private final RabbitNotificationPublisher publisher = new RabbitNotificationPublisher(new ConfirmedRabbitPublisher(template, 20), QUEUE);

	@Test
	void publishesTheIdAsAPersistentJsonMessage() {
		doAnswer(call -> {
			var configuration = new NotificationQueueConfiguration();
			var converter = configuration.notificationMessageConverter(configuration.notificationJsonMapper());
			var properties = new MessageProperties();
			properties.setDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
			var message = converter.toMessage(call.getArgument(2), properties);
			MessagePostProcessor persistentDelivery = call.getArgument(3);
			var published = persistentDelivery.postProcessMessage(message);
			assertThat(published.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
			assertThat(published.getMessageProperties().getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
			assertThat(published.getBody()).asString().isEqualTo("{\"notificationId\":\"" + id + "\",\"retryCount\":0}");
			CorrelationData correlation = call.getArgument(4);
			correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
			return null;
		}).when(template).convertAndSend(eq(""), eq(QUEUE), eq(new NotificationMessage(id)),
				any(MessagePostProcessor.class), any(CorrelationData.class));

		publisher.publish(id);
	}

	@Test
	void treatsAnUnroutableReturnAsFailureEvenWhenTheBrokerAcknowledges() {
		onPublish(correlation -> {
			correlation.setReturned(new ReturnedMessage(new Message(new byte[0]), 312, "NO_ROUTE", "", QUEUE));
			correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
		});

		assertThatThrownBy(() -> publisher.publish(id)).isInstanceOf(NotificationPublicationException.class);
	}

	@Test
	void reportsABrokerNackAsKnownFailure() {
		onPublish(correlation -> correlation.getFuture().complete(new CorrelationData.Confirm(false, null)));

		assertThatThrownBy(() -> publisher.publish(id)).isInstanceOf(NotificationPublicationException.class);
	}

	@Test
	void reportsAConfirmationTimeoutAsUnconfirmed() {
		assertThatThrownBy(() -> publisher.publish(id)).isInstanceOf(NotificationPublicationUnconfirmedException.class);
	}

	@Test
	void reportsAChannelShutdownBeforeConfirmationAsUnconfirmed() {
		onPublish(correlation -> correlation.getFuture().complete(new CorrelationData.Confirm(false, "Channel closed")));

		assertThatThrownBy(() -> publisher.publish(id)).isInstanceOf(NotificationPublicationUnconfirmedException.class);
	}

	private void onPublish(Consumer<CorrelationData> complete) {
		doAnswer(call -> {
			complete.accept(call.getArgument(4));
			return null;
		}).when(template).convertAndSend(eq(""), eq(QUEUE), eq(new NotificationMessage(id)),
				any(MessagePostProcessor.class), any(CorrelationData.class));
	}
}
