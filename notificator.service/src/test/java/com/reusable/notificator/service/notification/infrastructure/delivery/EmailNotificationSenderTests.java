package com.reusable.notificator.service.notification.infrastructure.delivery;

import java.net.ConnectException;
import java.util.List;
import java.util.Properties;

import com.reusable.notificator.service.notification.application.channel.NotificationDeliveryException;
import com.reusable.notificator.service.notification.model.Channel;
import com.reusable.notificator.service.notification.model.NotificationContent;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailNotificationSenderTests {

	private final JavaMailSender mailSender = mock(JavaMailSender.class);
	private final EmailNotificationSender sender = new EmailNotificationSender(mailSender, "notifications@example.com");

	@Test
	void sendsUtf8PlainTextToTheConfiguredRecipients() throws Exception {
		var email = prepareEmail();
		sender.send(new EmailNotificationRequest(List.of("student@example.com", "teacher@example.com"),
				"Reunião", "Olá!\nSee you tomorrow.", List.of("team@example.com"), List.of("archive@example.com")));

		verify(mailSender).send(email);
		assertThat(email.getFrom()).extracting(Object::toString).containsExactly("notifications@example.com");
		assertThat(email.getRecipients(RecipientType.TO)).extracting(Object::toString)
				.containsExactly("student@example.com", "teacher@example.com");
		assertThat(email.getRecipients(RecipientType.CC)).extracting(Object::toString).containsExactly("team@example.com");
		assertThat(email.getRecipients(RecipientType.BCC)).extracting(Object::toString).containsExactly("archive@example.com");
		assertThat(email.getSubject()).isEqualTo("Reunião");
		assertThat(email.getContent()).isEqualTo("Olá!\nSee you tomorrow.");
	}

	@Test
	void emailStrategyReusesThePlainTextSender() throws Exception {
		var email = prepareEmail();
		sender.send(new NotificationContent("reader@example.com", "Reminder", "Test body"));

		assertThat(sender.channel()).isEqualTo(Channel.EMAIL);
		verify(mailSender).send(email);
		assertThat(email.getRecipients(RecipientType.TO)).extracting(Object::toString).containsExactly("reader@example.com");
		assertThat(email.getContent()).isEqualTo("Test body");
	}

	@Test
	void emailStrategyClassifiesConnectionFailuresWithoutExposingThem() {
		var email = prepareEmail();
		doThrow(new MailSendException("Internal host", new ConnectException("Internal address")))
				.when(mailSender).send(email);

		assertThatThrownBy(() -> sender.send(new NotificationContent("reader@example.com", "Reminder", "Test body")))
				.isInstanceOfSatisfying(NotificationDeliveryException.class, failure -> {
					assertThat(failure.isRetryable()).isTrue();
					assertThat(failure.getMessage()).isEqualTo("SMTP is temporarily unavailable.");
				});
	}

	private MimeMessage prepareEmail() {
		var email = new MimeMessage(Session.getInstance(new Properties()));
		when(mailSender.createMimeMessage()).thenReturn(email);
		return email;
	}
}
