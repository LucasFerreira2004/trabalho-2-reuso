package com.reusable.notificator.service.notification.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.reusable.notificator.service.Application;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.model.Status;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("gateway")
@EnabledIfEnvironmentVariable(named = "RUN_RABBITMQ_TESTS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NotificationRequestControllerTests {

	private static final String INTAKE = "notifications.gateway-test." + UUID.randomUUID();
	private static final String DELIVERY = INTAKE + ".delivery";
	private static final String EMAIL = """
			{"source":"gateway-test","channel":"EMAIL","recipient":"reader@example.com",
			"subject":"Gateway test","message":"Notification test"}
			""";

	@LocalServerPort
	private int port;

	@Autowired
	private RabbitAdmin admin;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private NotificationRequestStore requests;

	@Autowired
	private NotificationRepository notifications;

	private final HttpClient http = HttpClient.newHttpClient();
	private final JsonMapper json = JsonMapper.builder().build();
	private final Set<UUID> requestIds = new HashSet<>();

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry properties) {
		properties.add("notification.intake.queue", () -> INTAKE);
		properties.add("notification.intake.dead-letter-exchange", () -> INTAKE + ".dlx");
		properties.add("notification.intake.dead-letter-queue", () -> INTAKE + ".dlq");
	}

	@AfterEach
	void removeSubmittedRequests() {
		admin.purgeQueue(INTAKE);
		for (var id : requestIds) {
			var notificationId = requests.find(id).map(NotificationRequestReceipt::notificationId);
			jdbc.sql("DELETE FROM notification_requests WHERE request_id = :id").param("id", id).update();
			notificationId.ifPresent(notifications::deleteById);
		}
		requestIds.clear();
	}

	@AfterAll
	void deleteTopology() {
		for (var queue : Set.of(INTAKE, DELIVERY)) {
			admin.deleteQueue(queue);
			admin.deleteQueue(queue + ".dlq");
			admin.deleteExchange(queue + ".dlx");
		}
		http.close();
	}

	@Test
	void acceptsWhileCoreIsOfflineAndDeliversWhenCoreStarts() throws Exception {
		var id = UUID.randomUUID();
		var accepted = post(id, EMAIL);
		assertThat(accepted.statusCode()).isEqualTo(202);
		assertThat(accepted.headers().firstValue("Location")).contains("/requests/" + id);
		var queued = json.readTree(get("/requests/" + id).body());
		assertThat(queued.path("requestStatus").asString()).isEqualTo("QUEUED");
		assertThat(queued.path("notificationId").isNull()).isTrue();
		assertThat(post(id, EMAIL).statusCode()).isEqualTo(202);
		assertThat(admin.getQueueInfo(INTAKE).getMessageCount()).isEqualTo(1);

		try (var core = new SpringApplicationBuilder(Application.class).registerShutdownHook(false)
				.run("--server.port=0", "--notification.intake.queue=" + INTAKE,
						"--notification.intake.dead-letter-exchange=" + INTAKE + ".dlx",
						"--notification.intake.dead-letter-queue=" + INTAKE + ".dlq",
						"--notification.queue=" + DELIVERY, "--notification.dead-letter-exchange=" + DELIVERY + ".dlx",
						"--notification.dead-letter-queue=" + DELIVERY + ".dlq")) {
			var sent = awaitSent(id);
			assertThat(sent.requestStatus()).isEqualTo(NotificationRequestReceipt.State.ACCEPTED);
			assertThat(sent.notificationId()).isNotNull();
			assertThat(sent.attempts()).isEqualTo(1);
			assertThat(json.readTree(post(id, EMAIL).body()).path("notificationId").asString())
					.isEqualTo(sent.notificationId().toString());
		}
	}

	@Test
	void rejectsMalformedOversizedAndConflictingRequests() throws Exception {
		var id = UUID.randomUUID();
		assertThat(post(id, EMAIL + "{}").statusCode()).isEqualTo(400);
		assertThat(post(id, " ".repeat(33 * 1024)).statusCode()).isEqualTo(413);
		assertThat(get("/requests/" + id).statusCode()).isEqualTo(404);
		assertThat(post(id, EMAIL).statusCode()).isEqualTo(202);
		assertThat(post(id, EMAIL.replace("reader@example.com", "another@example.com")).statusCode()).isEqualTo(409);
		assertThat(admin.getQueueInfo(INTAKE).getMessageCount()).isEqualTo(1);
		var paths = json.readTree(get("/v3/api-docs").body()).path("paths");
		assertThat(paths.path("/requests").has("post")).isTrue();
		assertThat(paths.path("/requests/{id}").has("get")).isTrue();
		assertThat(paths.has("/notifications")).isFalse();
	}

	@Test
	void recoversAnUnroutableRequestUsingTheSameKey() throws Exception {
		admin.initialize();
		admin.deleteQueue(INTAKE);
		var id = UUID.randomUUID();
		try {
			assertThat(post(id, EMAIL).statusCode()).isEqualTo(503);
			var receipt = json.readTree(get("/requests/" + id).body());
			assertThat(receipt.path("requestStatus").asString()).isEqualTo("RECEIVED");
		} finally {
			admin.initialize();
		}
		assertThat(post(id, EMAIL).statusCode()).isEqualTo(202);
		assertThat(admin.getQueueInfo(INTAKE).getMessageCount()).isEqualTo(1);
	}

	private NotificationRequestReceipt awaitSent(UUID id) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		do {
			var response = get("/requests/" + id);
			assertThat(response.statusCode()).isEqualTo(200);
			var receipt = json.readValue(response.body(), NotificationRequestReceipt.class);
			if (receipt.deliveryStatus() == Status.SENT) {
				return receipt;
			}
			Thread.sleep(100);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Request did not reach SENT: " + requests.find(id));
	}

	private HttpResponse<String> post(UUID id, String body) throws Exception {
		requestIds.add(id);
		return http.send(request("/requests").header("Idempotency-Key", id.toString()).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> get(String path) throws Exception {
		return http.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
	}
}
