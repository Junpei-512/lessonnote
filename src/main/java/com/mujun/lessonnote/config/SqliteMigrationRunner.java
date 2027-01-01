package com.mujun.lessonnote.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptException;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Statement;

@Component
public class SqliteMigrationRunner implements ApplicationRunner {
	private final JdbcTemplate jdbc;

	/** SQLiteの起動時マイグレーションに使うJDBCテンプレートを受け取ります。 */
	public SqliteMigrationRunner(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 未適用の初期スキーマをトランザクション内で適用し、適用済み版を記録します。 */
	@Override
	public void run(ApplicationArguments args) {
		jdbc.execute((ConnectionCallback<Void>) connection -> {
			boolean previousAutoCommit = connection.getAutoCommit();
			connection.setAutoCommit(false);
			try {
				try (Statement statement = connection.createStatement()) {
					statement.execute("""
							CREATE TABLE IF NOT EXISTS schema_history (
								version INTEGER PRIMARY KEY,
								applied_at TEXT NOT NULL
							)
							""");
				}
				boolean initialized;
				try (var statement = connection.prepareStatement(
						"SELECT COUNT(*) FROM schema_history WHERE version = 1");
					 var result = statement.executeQuery()) {
					initialized = result.next() && result.getInt(1) > 0;
				}
				if (!initialized) {
					ScriptUtils.executeSqlScript(connection,
							new EncodedResource(new ClassPathResource("db/migration/V1__initial_schema.sql"),
									StandardCharsets.UTF_8));
					try (var statement = connection.prepareStatement(
							"INSERT INTO schema_history(version, applied_at) VALUES (1, ?)")) {
						statement.setString(1, JapanTime.now().toString());
						statement.executeUpdate();
					}
				}
				connection.commit();
			} catch (SQLException | ScriptException exception) {
				connection.rollback();
				throw exception;
			} finally {
				connection.setAutoCommit(previousAutoCommit);
			}
			return null;
		});
	}
}
