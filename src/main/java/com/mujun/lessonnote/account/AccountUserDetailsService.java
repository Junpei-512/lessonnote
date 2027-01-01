package com.mujun.lessonnote.account;

import com.mujun.lessonnote.config.JapanTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Service
public class AccountUserDetailsService implements UserDetailsService {
	private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
	private final JdbcTemplate jdbc;

	/** アカウント情報の検索に使うJDBCテンプレートを受け取ります。 */
	public AccountUserDetailsService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** メールアドレスからアカウントを検索し、認証用ユーザー情報を返します。 */
	@Override
	public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
		var accounts = jdbc.queryForList(
				"SELECT email, password_hash, role, active, locked_until FROM account WHERE email = ? COLLATE NOCASE",
				username);
		if (accounts.isEmpty()) {
			throw new UsernameNotFoundException("Account not found");
		}
		var account = accounts.getFirst();
		String lockedUntil = (String) account.get("locked_until");
		boolean unlocked = lockedUntil == null
				|| LocalDateTime.parse(lockedUntil, FORMAT).isBefore(JapanTime.now());
		return User.withUsername((String) account.get("email"))
				.password((String) account.get("password_hash"))
				.authorities("ROLE_" + account.get("role"))
				.disabled(((Number) account.get("active")).intValue() != 1)
				.accountLocked(!unlocked)
				.build();
	}
}
