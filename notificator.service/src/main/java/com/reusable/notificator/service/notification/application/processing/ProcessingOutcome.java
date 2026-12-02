package com.reusable.notificator.service.notification.application.processing;

public record ProcessingOutcome(ProcessingResult result, int retryCount) {
}