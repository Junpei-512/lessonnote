package com.mujun.lessonnote;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@SpringBootApplication
public class LessonnoteApplication {

	/** データ保存先を準備して、Spring Bootアプリケーションを起動します。 */
	public static void main(String[] args) {
		try {
			Files.createDirectories(Path.of("./data"));
		} catch (IOException exception) {
			throw new IllegalStateException("Could not create the SQLite data directory", exception);
		}
		SpringApplication.run(LessonnoteApplication.class, args);
	}

}
