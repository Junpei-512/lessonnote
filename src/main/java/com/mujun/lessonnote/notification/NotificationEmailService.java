package com.mujun.lessonnote.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
@ConditionalOnProperty(prefix = "spring.mail", name = "host")
public class NotificationEmailService {
	private static final Logger log = LoggerFactory.getLogger(NotificationEmailService.class);
	private final JavaMailSender mailSender;
	private final JdbcTemplate jdbc;
	private final String from;
	private final String baseUrl;

	/** SMTP送信、宛先検索、送信元、アプリURLをメール通知に設定します。 */
	public NotificationEmailService(JavaMailSender mailSender, JdbcTemplate jdbc,
			@Value("${app.mail.from:noreply@localhost}") String from,
			@Value("${app.base-url:http://localhost:8080}") String baseUrl) {
		this.mailSender = mailSender;
		this.jdbc = jdbc;
		this.from = from;
		this.baseUrl = baseUrl;
	}

	/** 通知のトランザクション完了後、個人情報を含めずに案内メールを送信します。 */
	@TransactionalEventListener
	public void send(NotificationCreated event) {
		String address = jdbc.queryForObject("SELECT email FROM account WHERE id = ?", String.class, event.accountId());
		var mail = new SimpleMailMessage();
		mail.setFrom(from);
		mail.setTo(address);
		mail.setSubject("おとのレッスンノートからのお知らせ");
		mail.setText(event.message() + "\n\nアプリにログインしてご確認ください。\n" + baseUrl + event.link());
		try {
			mailSender.send(mail);
		} catch (MailException ignored) {
			log.warn("Could not send notification email for account {}", event.accountId());
		}
	}
}
