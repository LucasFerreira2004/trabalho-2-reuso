package com.reusable.notificator.service.notification.infrastructure.messaging;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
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
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "RUN_RABBITMQ_TESTS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RabbitNotificationFlowTests {

	private static final String QUEUE = "notifications.test." + UUID.randomUUID();
	private static final String DLQ = QUEUE + ".dlq";
	private static final String DLX = QUEUE + ".dlx";
	private static final String INTAKE = QUEUE + ".intake";
	private static final String INTAKE_DLQ = INTAKE + ".dlq";
	private static final String INTAKE_DLX = INTAKE + ".dlx";
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final AtomicInteger acceptedTelegramRequests = new AtomicInteger();
	private static HttpServer telegram;

	@LocalServerPort
	private int port;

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

	private final HttpClient http = HttpClient.newHttpClient();
	private final Set<UUID> createdRequests = new HashSet<>();

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry properties) throws IOException {
		telegram = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		telegram.createContext("/bottest-token/sendMessage", exchange -> {
			try (exchange) {
				var request = JSON.readTree(exchange.getRequestBody());
				boolean accepted = request.path("chat_id").asLong() == -1234;
				if (accepted) {
					acceptedTelegramRequests.incrementAndGet();
				}
				var response = (accepted ? "{\"ok\":true}" : "{\"ok\":false,\"error_code\":400}")
						.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(accepted ? 200 : 400, response.length);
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
	}

	@Test
	void deliversEmailThroughSmtp() throws Exception {
		var id = submit(Map.of("channel", "EMAIL", "source", "rabbitmq-test", "recipient", "reader@example.com",
				"subject", "Integration test", "message", "Test via RabbitMQ and SMTP"));

		var details = awaitFinalStatus(id);
		assertThat(details.path("status").asString()).isEqualTo("SENT");
		assertThat(details.path("attempts").asInt()).isEqualTo(1);
		assertThat(details.path("sentAt").isString()).isTrue();
	}

	@Test
	void deliversTelegramAndAllowsRedeliveryWithoutRepeatingTheSend() throws Exception {
		int previousRequests = acceptedTelegramRequests.get();
		var requestId = UUID.randomUUID();
		publishIntake(requestId, telegramRequest("-1234"));
		publishIntake(requestId, telegramRequest("-1234"));
		var id = awaitReceipt(requestId, State.ACCEPTED).notificationId();
		assertThat(awaitFinalStatus(id).path("status").asString()).isEqualTo("SENT");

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
		assertThat(awaitFinalStatus(id).path("attempts").asInt()).isEqualTo(1);
	}

	@Test
	void deadLettersDefinitiveFailureOnce() throws Exception {
		var id = submit(telegramRequest("-9999"));

		var details = awaitFinalStatus(id);
		assertThat(details.path("status").asString()).isEqualTo("FAILED");
		assertThat(details.path("attempts").asInt()).isEqualTo(1);
		assertThat(details.path("errorMessage").asString()).isEqualTo("Telegram rejected the message.");
		assertRejected(id);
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

	private JsonNode awaitFinalStatus(UUID id) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		do {
			var response = http.send(HttpRequest.newBuilder(apiUri("/notifications/" + id))
					.timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertThat(response.statusCode()).isEqualTo(200);
			var details = JSON.readTree(response.body());
			var status = details.path("status").asString();
			if (status.equals("SENT") || status.equals("FAILED")) {
				return details;
			}
			Thread.sleep(100);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Notification did not reach a final status: " + id);
	}

	private void assertRejected(UUID id) {
		var message = rabbit.receive(DLQ, 5000);
		assertThat(message).isNotNull();
		assertThat(JSON.readValue(message.getBody(), NotificationMessage.class).notificationId()).isEqualTo(id);
		assertThat(message.getMessageProperties().getXDeathHeader()).singleElement().satisfies(death -> {
			assertThat(death.get("queue")).hasToString(QUEUE);
			assertThat(death.get("reason")).hasToString("rejected");
			assertThat(death.get("count")).isEqualTo(1L);
		});
	}

	private URI apiUri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}
}
