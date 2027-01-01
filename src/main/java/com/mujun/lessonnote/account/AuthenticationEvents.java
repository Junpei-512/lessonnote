package com.mujun.lessonnote.account;

import com.mujun.lessonnote.config.JapanTime;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Component
public class AuthenticationEvents {
	private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
	private final JdbcTemplate jdbc;

	/** 認証結果をアカウント情報へ反映するためのJDBCテンプレートを受け取ります。 */
	public AuthenticationEvents(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** ログイン失敗回数を加算し、5回目の失敗から15分間アカウントをロックします。 */
	@EventListener
	public void failed(AuthenticationFailureBadCredentialsEvent event) {
		String email = event.getAuthentication().getName();
		jdbc.update("""
				UPDATE account
				SET failed_count = failed_count + 1,
				    locked_until = CASE WHEN failed_count + 1 >= 5 THEN ? ELSE locked_until END
				WHERE email = ? COLLATE NOCASE
				""", JapanTime.now().plusMinutes(15).format(FORMAT), email);
	}

	/** ログイン成功時に失敗回数とロック期限をリセットします。 */
	@EventListener
	public void succeeded(AuthenticationSuccessEvent event) {
		jdbc.update("UPDATE account SET failed_count = 0, locked_until = NULL WHERE email = ? COLLATE NOCASE",
				event.getAuthentication().getName());
	}
}
