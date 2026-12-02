package com.reusable.notificator.service.notification.application.submission;

/** The broker may have accepted the message, but publication could not be confirmed. */
public class NotificationPublicationUnconfirmedException extends RuntimeException {

	public NotificationPublicationUnconfirmedException(String message, Throwable cause) {
		super(message, cause);
	}
}
