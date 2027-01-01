package com.mujun.lessonnote.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

	/** URLごとのロール制御、フォームログイン、ログアウトを含むセキュリティ設定を構成します。 */
	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
				.authorizeHttpRequests(authorize -> authorize
						.requestMatchers("/login", "/setup", "/css/**", "/images/**", "/error").permitAll()
						.requestMatchers("/admin/**").hasRole("ADMIN")
						.requestMatchers("/my/**").hasAnyRole("STUDENT", "GUARDIAN")
						.requestMatchers("/students/**", "/enrollments/**", "/lessons/**", "/schedules/**",
								"/change-requests/**", "/api/**").hasAnyRole("ADMIN", "TEACHER")
						.anyRequest().authenticated())
				.formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/", true).permitAll())
				.logout(logout -> logout.logoutSuccessUrl("/login?logout"))
				.sessionManagement(session -> session.maximumSessions(1))
				.build();
	}

	/** パスワード保存・照合に使用するBCryptエンコーダーを提供します。 */
	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}
}
