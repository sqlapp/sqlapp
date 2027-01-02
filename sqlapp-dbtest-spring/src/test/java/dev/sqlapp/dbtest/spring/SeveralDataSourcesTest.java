/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import dev.sqlapp.dbtest.DataSet;
import dev.sqlapp.dbtest.ExpectedDataSet;

/** The transaction manager is the one of the primary {@code DataSource}. */
@SpringJUnitConfig
class SeveralDataSourcesTest {

	@Configuration
	static class Config {
		@Bean
		@Primary
		DataSource main() {
			return TestDatabase.create();
		}

		@Bean
		DataSource other() {
			return TestDatabase.create();
		}

		@Bean
		PlatformTransactionManager transactionManager(final DataSource dataSource) {
			return new DataSourceTransactionManager(dataSource);
		}
	}

	@Autowired
	DataSource main;
	@Autowired
	@Qualifier("other")
	DataSource other;
	final DataSource onlyAField = TestDatabase.create();

	@BeforeEach
	void reset() {
		for (final DataSource dataSource : new DataSource[] { main, other }) {
			final var template = new JdbcTemplate(dataSource);
			template.update("DELETE FROM users");
			template.update("INSERT INTO users VALUES (99, 'before')");
		}
	}

	@Test
	@DataSet("users.yml")
	void commitsWithoutATransactionAndPrefersThePrimaryBean() {
		assertEquals("Satoh,Suzuki", TestDatabase.committed(main));
		assertEquals("before", TestDatabase.committed(other));
	}

	@Test
	@Transactional
	@DataSet(value = "users.yml", dataSource = "other")
	@ExpectedDataSet("empty.yml")
	void commitsToADataSourceThatTheTransactionDoesNotManage() {
		assertEquals("Satoh,Suzuki", TestDatabase.committed(other));
		// Spring keeps this connection for the rest of the transaction, without managing it.
		assertEquals(2, new JdbcTemplate(other).queryForObject("SELECT COUNT(*) FROM users", Integer.class));
		dev.sqlapp.dbtest.DbTest.of(other).relativeTo(SeveralDataSourcesTest.class).load("before.yml");
		assertEquals("before", TestDatabase.committed(other));
		new JdbcTemplate(main).update("DELETE FROM users");
	}

	@Test
	@DataSet(value = "users.yml", dataSource = "onlyAField")
	void aNameThatIsNoBeanIsAField() {
		assertEquals("Satoh,Suzuki", TestDatabase.committed(onlyAField));
		assertEquals("before", TestDatabase.committed(main));
	}

	static boolean failingEnabled;

	@Test
	void severalBeansWithoutAPrimaryOneAreAnError() {
		failingEnabled = true;
		final var failure = EngineTestKit.engine("junit-jupiter").selectors(selectClass(Ambiguous.class)).execute()
				.testEvents().failed().list().getFirst().getRequiredPayload(TestExecutionResult.class).getThrowable()
				.orElseThrow();
		assertTrue(failure.getMessage().startsWith("Several DataSource beans and none is primary: [one, two]"),
				failure.toString());
	}

	/** Run only through the test kit. */
	@EnabledIf("enabled")
	@SpringJUnitConfig
	static class Ambiguous {
		static boolean enabled() {
			return failingEnabled;
		}

		@Configuration
		static class Config {
			@Bean
			DataSource one() {
				return TestDatabase.create();
			}

			@Bean
			DataSource two() {
				return TestDatabase.create();
			}
		}

		@Test
		@DataSet("users.yml")
		void ambiguous() {
		}
	}
}
