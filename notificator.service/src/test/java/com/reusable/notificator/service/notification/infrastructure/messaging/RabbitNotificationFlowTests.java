package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublisher;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.infrastructure.persistence.Notification;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.model.Status;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "RUN_RABBITMQ_TESTS", matches = "true")
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RabbitNotificationFlowTests {

	private static final String QUEUE = "notifications.test." + UUID.randomUUID();
	private static final String DLQ = QUEUE + ".dlq";
	private static final String DLX = QUEUE + ".dlx";
	private static final String INTAKE = QUEUE + ".intake";
	private static final String INTAKE_DLQ = INTAKE + ".dlq";
	private static final String INTAKE_DLX = INTAKE + ".dlx";
	private static final String RETRY_RETURN = QUEUE + ".retry.return";
	private static final String RETRY_FIRST = QUEUE + ".retry.15m";
	private static final String RETRY_SECOND = QUEUE + ".retry.1h";
	private static final String RETRY_THIRD = QUEUE + ".retry.4h";
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final AtomicInteger acceptedTelegramRequests = new AtomicInteger();
	private static HttpServer telegram;

	@Autowired
	private RabbitTemplate rabbit;

	@Autowired
	private AmqpAdmin admin;

	@Autowired
	private NotificationPublisher publisher;

	@Autowired
	private RabbitListenerEndpointRegistry listeners;

	@Autowired
	private NotificationRepository repository;

	@Autowired
	private NotificationRequestStore requests;

	@Autowired
	private JdbcClient jdbc;

	private final Set<UUID> createdRequests = new HashSet<>();

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry properties) throws IOException {
		telegram = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		telegram.createContext("/bottest-token/sendMessage", exchange -> {
			try (exchange) {
				var request = JSON.readTree(exchange.getRequestBody());
				long chatId = request.path("chat_id").asLong();
				boolean accepted = chatId == -1234;
				boolean temporaryFailure = chatId == -5678;
				if (accepted) {
					acceptedTelegramRequests.incrementAndGet();
				}
				var status = accepted ? 200 : temporaryFailure ? 500 : 400;
				var response = (accepted ? "{\"ok\":true}"
						: "{\"ok\":false,\"error_code\":" + status + "}")
						.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(status, response.length);
				exchange.getResponseBody().write(response);
			}
		});
		telegram.start();
		properties.add("notification.telegram.api-url", () -> "http://127.0.0.1:" + telegram.getAddress().getPort());
		properties.add("notification.telegram.bot-token", () -> "test-token");
		properties.add("notification.queue", () -> QUEUE);
		properties.add("notification.dead-letter-queue", () -> DLQ);
		properties.add("notification.dead-letter-exchange", () -> DLX);
		properties.add("notification.intake.queue", () -> INTAKE);
		properties.add("notification.intake.dead-letter-queue", () -> INTAKE_DLQ);
		properties.add("notification.intake.dead-letter-exchange", () -> INTAKE_DLX);
		properties.add("notification.retry.return-exchange", () -> RETRY_RETURN);
		properties.add("notification.retry.queues.first.name", () -> RETRY_FIRST);
		properties.add("notification.retry.queues.first.duration", () -> "PT0.1S");
		properties.add("notification.retry.queues.second.name", () -> RETRY_SECOND);
		properties.add("notification.retry.queues.second.duration", () -> "PT0.1S");
		properties.add("notification.retry.queues.third.name", () -> RETRY_THIRD);
		properties.add("notification.retry.queues.third.duration", () -> "PT0.1S");
	}

	@AfterEach
	void deleteTestNotifications() {
		for (var requestId : createdRequests) {
			var notificationId = requests.find(requestId).map(NotificationRequestReceipt::notificationId);
			jdbc.sql("DELETE FROM notification_requests WHERE request_id = :id").param("id", requestId).update();
			notificationId.ifPresent(repository::deleteById);
		}
		createdRequests.clear();
	}

	@AfterAll
	void deleteTestTopology() {
		telegram.stop(0);
		listeners.getListenerContainer("notificationIntakeListener").stop();
		listeners.getListenerContainer("notificationListener").stop();
		admin.deleteQueue(QUEUE);
		admin.deleteQueue(DLQ);
		admin.deleteExchange(DLX);
		admin.deleteQueue(INTAKE);
		admin.deleteQueue(INTAKE_DLQ);
		admin.deleteExchange(INTAKE_DLX);
		admin.deleteQueue(RETRY_FIRST);
		admin.deleteQueue(RETRY_SECOND);
		admin.deleteQueue(RETRY_THIRD);
		admin.deleteExchange(RETRY_RETURN);
	}

	@Test
	void deliversEmailThroughSmtp() throws Exception {
		var id = submit(Map.of("channel", "EMAIL", "source", "rabbitmq-test", "recipient", "reader@example.com",
				"subject", "Integration test", "message", "Test via RabbitMQ and SMTP"));

		var details = awaitFinalStatus(id);
		assertThat(details.getStatus()).isEqualTo(Status.SENT);
		assertThat(details.getAttempts()).isEqualTo(1);
		assertThat(details.getSentAt()).isNotNull();
	}

	@Test
	void deliversTelegramAndAllowsRedeliveryWithoutRepeatingTheSend() throws Exception {
		int previousRequests = acceptedTelegramRequests.get();
		var requestId = UUID.randomUUID();
		publishIntake(requestId, telegramRequest("-1234"));
		publishIntake(requestId, telegramRequest("-1234"));
		var id = awaitReceipt(requestId, State.ACCEPTED).notificationId();
		assertThat(awaitFinalStatus(id).getStatus()).isEqualTo(Status.SENT);

		// A conflicting message is queued behind the duplicate and confirms both were consumed.
		publishIntake(requestId, telegramRequest("-9999"));
		assertIntakeRejected(requestId);
		assertThat(requests.find(requestId).orElseThrow().notificationId()).isEqualTo(id);

		publisher.publish(id);
		var unknownId = UUID.randomUUID();
		publisher.publish(unknownId);
		// The queue has one consumer. Receiving the later rejection shows the duplicate was handled first.
		assertRejected(unknownId);
		assertThat(acceptedTelegramRequests.get()).isEqualTo(previousRequests + 1);
		assertThat(awaitFinalStatus(id).getAttempts()).isEqualTo(1);
	}

	@Test
	void deadLettersDefinitiveFailureOnce() throws Exception {
		var id = submit(telegramRequest("-9999"));

		var details = awaitFinalStatus(id);
		assertThat(details.getStatus()).isEqualTo(Status.FAILED);
		assertThat(details.getAttempts()).isEqualTo(1);
		assertThat(details.getErrorMessage()).isEqualTo("Telegram rejected the message.");
		assertRejected(id);
	}

	@Test
	void retriesTemporaryFailuresThroughAllQueuesBeforeDeadLettering() throws Exception {
		var id = submit(telegramRequest("-5678"));

		var details = awaitFinalStatus(id);
		assertThat(details.getStatus()).isEqualTo(Status.FAILED);
		assertThat(details.getRetryCount()).isEqualTo(3);
		assertThat(details.getAttempts()).isEqualTo(12);
		assertThat(details.getErrorMessage()).isEqualTo("Telegram is temporarily unavailable.");
		assertRejected(id);
	}

	@Test
	void acceptsRequestsDirectlyFromAmqpWhileTheIntakeConsumerIsOffline() throws Exception {
		var intakeListener = listeners.getListenerContainer("notificationIntakeListener");
		intakeListener.stop();
		var requestId = UUID.randomUUID();
		try {
			publishIntake(requestId, telegramRequest("-1234"));
			assertThat(admin.getQueueInfo(INTAKE).getMessageCount()).isEqualTo(1);
			assertThat(requests.find(requestId)).isEmpty();
		} finally {
			intakeListener.start();
		}
		var receipt = awaitReceipt(requestId, State.ACCEPTED);
		assertThat(awaitFinalStatus(receipt.notificationId()).getStatus()).isEqualTo(Status.SENT);
	}

	@Test
	void rejectsPublicationWithoutARoute() {
		var unroutable = new RabbitNotificationPublisher(new ConfirmedRabbitPublisher(rabbit, 5000), QUEUE + ".absent");

		assertThatThrownBy(() -> unroutable.publish(UUID.randomUUID()))
				.isInstanceOf(NotificationPublicationException.class)
				.hasMessage("RabbitMQ could not route the notification.");
	}

	@Test
	void tracksInvalidRequestsAndDeadLettersThemAtIntake() throws Exception {
		var requestId = UUID.randomUUID();
		publishIntake(requestId, Map.of("channel", "EMAIL", "source", "rabbitmq-test", "recipient", "invalid",
				"subject", "Reminder", "message", "Test"));
		var rejected = awaitReceipt(requestId, State.REJECTED);
		assertThat(rejected.notificationId()).isNull();
		assertThat(rejected.errorMessage()).contains("email address");
		assertIntakeRejected(requestId);
	}

	private Map<String, String> telegramRequest(String chatId) {
		return Map.of("channel", "TELEGRAM", "source", "rabbitmq-test", "recipient", chatId, "message", "Test via RabbitMQ");
	}

	private UUID submit(Map<String, String> request) throws Exception {
		var requestId = UUID.randomUUID();
		publishIntake(requestId, request);
		return awaitReceipt(requestId, State.ACCEPTED).notificationId();
	}

	private void publishIntake(UUID requestId, Map<String, String> request) {
		createdRequests.add(requestId);
		var payload = new NotificationIntakeMessage(requestId, JSON.convertValue(request, SubmitNotificationRequest.class));
		rabbit.send(INTAKE, MessageBuilder.withBody(JSON.writeValueAsBytes(payload))
				.setContentType(MessageProperties.CONTENT_TYPE_JSON).setDeliveryMode(MessageDeliveryMode.PERSISTENT).build());
	}

	private NotificationRequestReceipt awaitReceipt(UUID requestId, State state) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		do {
			var receipt = requests.find(requestId).orElse(null);
			if (receipt != null && receipt.requestStatus() == state) {
				return receipt;
			}
			Thread.sleep(100);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Request did not reach " + state + ": " + requests.find(requestId));
	}

	private void assertIntakeRejected(UUID requestId) {
		var message = rabbit.receive(INTAKE_DLQ, 5000);
		assertThat(message).isNotNull();
		assertThat(JSON.readValue(message.getBody(), NotificationIntakeMessage.class).requestId()).isEqualTo(requestId);
		assertThat(message.getMessageProperties().getXDeathHeader()).singleElement().satisfies(death -> {
			assertThat(death.get("queue")).hasToString(INTAKE);
			assertThat(death.get("reason")).hasToString("rejected");
		});
	}

	private Notification awaitFinalStatus(UUID id) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		do {
			var notification = repository.findById(id).orElseThrow();
			if (notification.getStatus() == Status.SENT || notification.getStatus() == Status.FAILED) {
				return notification;
			}
			Thread.sleep(100);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Notification did not reach a final status: " + id);
	}

	private void assertRejected(UUID id) {
		var message = rabbit.receive(DLQ, 5000);
		assertThat(message).isNotNull();
		assertThat(JSON.readValue(message.getBody(), NotificationMessage.class).notificationId()).isEqualTo(id);
		var rejectedDeath = message.getMessageProperties().getXDeathHeader().stream()
				.filter(death -> QUEUE.equals(death.get("queue")) && "rejected".equals(death.get("reason")))
				.findFirst().orElseThrow();
		assertThat(rejectedDeath.get("count")).isEqualTo(1L);
	}

}
