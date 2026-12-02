package com.reusable.notificator.service.notification.api;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

import com.reusable.notificator.service.notification.application.submission.NotificationPublicationException;
import com.reusable.notificator.service.notification.application.submission.NotificationPublicationUnconfirmedException;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt;
import com.reusable.notificator.service.notification.application.submission.NotificationRequestReceipt.State;
import com.reusable.notificator.service.notification.application.submission.SubmitNotificationRequest;
import com.reusable.notificator.service.notification.infrastructure.messaging.NotificationIntakeMessage;
import com.reusable.notificator.service.notification.infrastructure.messaging.NotificationIntakePublisher;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore;
import com.reusable.notificator.service.notification.infrastructure.persistence.NotificationRequestStore.RequestConflict;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Profile("gateway")
@RequestMapping("/requests")
class NotificationRequestController {

	private static final int MAX_BODY_BYTES = 32 * 1024;

	private final NotificationRequestStore requests;
	private final NotificationIntakePublisher publisher;
	private final ObjectReader reader;

	NotificationRequestController(NotificationRequestStore requests, NotificationIntakePublisher publisher, JsonMapper json) {
		this.requests = requests;
		this.publisher = publisher;
		this.reader = json.readerFor(SubmitNotificationRequest.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "Queue a notification request", requestBody = @RequestBody(required = true,
			content = @Content(schema = @Schema(implementation = SubmitNotificationRequest.class))))
	@ApiResponse(responseCode = "202", description = "Request queued")
	@ApiResponse(responseCode = "400", description = "Invalid JSON or request ID", content = @Content)
	@ApiResponse(responseCode = "409", description = "Request ID already used for a different notification", content = @Content)
	@ApiResponse(responseCode = "413", description = "Request body exceeds the size limit", content = @Content)
	@ApiResponse(responseCode = "503", description = "Queuing could not be confirmed", content = @Content)
	ResponseEntity<NotificationRequestReceipt> submit(@RequestHeader("Idempotency-Key") UUID requestId,
			HttpServletRequest request) throws IOException {
		var notification = decode(request);
		var receipt = requests.register(requestId, notification);
		if (receipt.requestStatus() == State.RECEIVED) {
			publisher.publish(new NotificationIntakeMessage(requestId, notification));
			requests.markQueued(requestId);
			receipt = requests.find(requestId).orElseThrow();
		}
		return ResponseEntity.accepted().location(URI.create("/requests/" + requestId)).body(receipt);
	}

	@GetMapping("/{id}")
	@Operation(summary = "Look up a queued request and its delivery status")
	ResponseEntity<NotificationRequestReceipt> find(@PathVariable UUID id) {
		return ResponseEntity.of(requests.find(id));
	}

	@ExceptionHandler(RequestConflict.class)
	ProblemDetail conflictingRequest(RequestConflict conflict) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, conflict.getMessage());
	}

	@ExceptionHandler({NotificationPublicationException.class, NotificationPublicationUnconfirmedException.class})
	ProblemDetail queuingFailure() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
				"Request queuing could not be confirmed. Retry with the same Idempotency-Key.");
	}

	private SubmitNotificationRequest decode(HttpServletRequest request) throws IOException {
		var bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
		if (bytes.length > MAX_BODY_BYTES) {
			throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Request body exceeds the size limit.");
		}
		try {
			SubmitNotificationRequest notification = reader.readValue(bytes);
			if (notification != null) {
				return notification;
			}
		} catch (JacksonException failure) {
			// Respond with a generic error because the parser may include part of the payload.
		}
		throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid notification JSON.");
	}
}
