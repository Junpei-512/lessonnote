package com.mujun.lessonnote;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.datasource.url=jdbc:sqlite:./build/test-lesson.db?foreign_keys=on&journal_mode=WAL&busy_timeout=5000")
class LessonnoteApplicationTests {

	@Test
	void contextLoads() {
	}

}
