package com.mujun.lessonnote.account;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class SetupController {
	private final JdbcTemplate jdbc;
	private final PasswordEncoder passwordEncoder;

	/** 初期管理者の保存とパスワード暗号化に使う依存関係を受け取ります。 */
	public SetupController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
	}

	/** アカウントが未作成なら初期設定へ、それ以外はログイン画面を表示します。 */
	@GetMapping("/login")
	String login() {
		if (!hasAccounts()) {
			return "redirect:/setup";
		}
		return "login";
	}

	/** 初期管理者が未登録の場合だけ、初期設定画面を表示します。 */
	@GetMapping("/setup")
	String setup() {
		return hasAccounts() ? "redirect:/login" : "setup";
	}

	/** 入力を検証し、初回の管理者アカウントと講師プロフィールを登録します。 */
	@PostMapping("/setup")
	@Transactional
	String createFirstAdmin(@RequestParam String name, @RequestParam String email,
			@RequestParam String password, RedirectAttributes redirect) {
		if (hasAccounts()) {
			return "redirect:/login";
		}
		if (name.isBlank() || !email.contains("@") || password.length() < 12) {
			redirect.addFlashAttribute("error", "氏名・メールアドレスを確認し、パスワードは12文字以上にしてください。");
			return "redirect:/setup";
		}
		jdbc.update("INSERT INTO account(email, password_hash, role) VALUES (?, ?, 'ADMIN')",
				email.trim(), passwordEncoder.encode(password));
		long accountId = jdbc.queryForObject("SELECT id FROM account WHERE email = ? COLLATE NOCASE",
				Long.class, email.trim());
		jdbc.update("INSERT INTO teacher(account_id, name) VALUES (?, ?)", accountId, name.trim());
		redirect.addFlashAttribute("message", "管理者アカウントを作成しました。ログインしてください。");
		return "redirect:/login";
	}

	/** 登録済みアカウント数を調べ、初回セットアップが必要か返します。 */
	private boolean hasAccounts() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM account", Integer.class) > 0;
	}
}
