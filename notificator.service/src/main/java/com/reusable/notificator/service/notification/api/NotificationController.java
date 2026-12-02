package com.reusable.notificator.service.notification.api;

import java.time.Instant;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationService;
import com.reusable.notificator.service.notification.infrastructure.persistence.Notification;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@Profile("!gateway")
@RequestMapping("/notifications")
class NotificationController {

	private final NotificationService service;

	NotificationController(NotificationService service) {
		this.service = service;
	}

	@GetMapping("/{id}")
	@Operation(summary = "Look up a notification by ID")
	@ApiResponse(responseCode = "200", description = "Notification found")
	@ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
	ResponseEntity<NotificationDetails> find(@PathVariable UUID id) {
		return ResponseEntity.of(service.find(id).map(NotificationDetails::from));
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	ProblemDetail invalidId() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid notification ID.");
	}

	record NotificationDetails(UUID id, String source, Channel channel, Status status, int attempts,
			Instant createdAt, Instant sentAt, String errorMessage) {

		static NotificationDetails from(Notification notification) {
			return new NotificationDetails(notification.getId(), notification.getSource(), notification.getChannel(),
					notification.getStatus(), notification.getAttempts(), notification.getCreatedAt(),
					notification.getSentAt(), notification.getErrorMessage());
		}
	}
}
