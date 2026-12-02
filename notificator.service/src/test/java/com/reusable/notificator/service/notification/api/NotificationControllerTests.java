package com.reusable.notificator.service.notification.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import com.reusable.notificator.service.notification.infrastructure.persistence.Notification;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRepository;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.NotificationContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class NotificationControllerTests {

	private final JsonMapper json = JsonMapper.builder().build();
	private UUID notificationId;

	@LocalServerPort
	private int port;

	@Autowired
	private NotificationRepository notifications;

	@AfterEach
	void removeNotification() {
		if (notificationId != null) {
			notifications.deleteById(notificationId);
		}
	}

	@Test
	void findsAnExistingNotification() throws Exception {
		notificationId = notifications.save(new Notification("integration-test", Channel.EMAIL,
				new NotificationContent("reader@example.com", "Reminder", "Your book is due."))).getId();

		var retrieved = get("/notifications/" + notificationId);
		assertThat(retrieved.statusCode()).isEqualTo(200);
		var details = json.readTree(retrieved.body());
		assertThat(details.path("status").asText()).isEqualTo("PENDING");
		assertThat(details.path("attempts").asInt()).isZero();
		assertThat(details.path("createdAt").asText()).isNotBlank();
	}

	@Test
	void rejectsInvalidIdsAndReportsUnknownIds() throws Exception {
		assertThat(get("/notifications/not-a-uuid").statusCode()).isEqualTo(400);
		assertThat(get("/notifications/" + UUID.randomUUID()).statusCode()).isEqualTo(404);
	}

	@Test
	void exposesLookupAndRequiresSubmissionThroughTheQueue() throws Exception {
		var response = get("/v3/api-docs");
		assertThat(response.statusCode()).isEqualTo(200);
		var paths = json.readTree(response.body()).path("paths");
		assertThat(paths.has("/notifications")).isFalse();
		assertThat(paths.path("/notifications/{id}").has("get")).isTrue();
		assertThat(get("/swagger-ui/index.html").statusCode()).isEqualTo(200);

		var direct = send(request("/notifications").header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{}")).build());
		assertThat(direct.statusCode()).isIn(404, 405);
	}

	private HttpResponse<String> get(String path) throws Exception {
		return send(request(path).GET().build());
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request, HttpResponse.BodyHandlers.ofString());
		}
	}
}
