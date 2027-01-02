/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import javax.sql.DataSource;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import dev.sqlapp.dbtest.DataSet;
import dev.sqlapp.dbtest.DbTest;
import dev.sqlapp.dbtest.ExpectedDataSet;
import dev.sqlapp.jdbc.spring.SqlappJdbcSpring;

@SpringJUnitConfig
@Transactional
class TransactionalTest {

	@Configuration
	static class Config {
		@Bean
		DataSource dataSource() {
			return TestDatabase.create();
		}

		@Bean
		PlatformTransactionManager transactionManager(final DataSource dataSource) {
			return new DataSourceTransactionManager(dataSource);
		}
	}

	public record Users(Integer id, String name) {
	}

	// No field of type DataSource: the bean is used.
	@Autowired
	JdbcTemplateHolder holder;

	/** Gives access to the database without a {@code DataSource} field in the test. */
	@org.springframework.stereotype.Component
	record JdbcTemplateHolder(DataSource dataSource) {
		JdbcTemplate template() {
			return new JdbcTemplate(dataSource);
		}
	}

	@Configuration
	@org.springframework.context.annotation.Import(JdbcTemplateHolder.class)
	static class HolderConfig {
	}

	@AfterTransaction
	void nothingIsCommitted() {
		assertEquals("before", TestDatabase.committed(holder.dataSource()));
	}

	@Test
	@DataSet("users.yml")
	@ExpectedDataSet("renamed.yml")
	void joinsTheTransactionOfTheTest() {
		assertEquals("before", TestDatabase.committed(holder.dataSource()));
		holder.template().update("UPDATE users SET name = 'Sato' WHERE id = 1");
	}

	@Test
	@DataSet("users.yml")
	@ExpectedDataSet("renamed.yml")
	void sharesTheTransactionWithSqlappJdbc() {
		final var jdbc = SqlappJdbcSpring.builder(holder.dataSource()).register(Users.class).build();
		jdbc.update(new Users(1, "Sato"));
	}

	@Test
	void theJavaApiJoinsToo() {
		final DbTest db = DbTest.of(holder.dataSource()).relativeTo(TransactionalTest.class);
		db.load("users.yml");
		db.assertMatches("users.yml");
	}

	@Test
	void differentWrappersOfOneDataSourceJoinToo() {
		DbTest.of(new TransactionAwareDataSourceProxy(holder.dataSource())).relativeTo(TransactionalTest.class)
				.load("users.yml");
		DbTest.of(new LazyConnectionDataSourceProxy(holder.dataSource())).relativeTo(TransactionalTest.class)
				.assertMatches("users.yml");
	}

	@Nested
	class Inner {
		@Test
		@DataSet("users.yml")
		@ExpectedDataSet("users.yml")
		void usesTheContextOfTheEnclosingClass() {
			assertEquals("before", TestDatabase.committed(holder.dataSource()));
		}
	}
}
