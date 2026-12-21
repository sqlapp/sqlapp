/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.sqlapp.jdbc.client.SqlappJdbcClient;

/**
 * Observes actual H2 Statement timeouts without waiting for wall-clock expiry.
 */
class SpringStatementTimeoutTest {
	private final List<Integer> executedTimeouts = new ArrayList<>();
	private Runnable afterExecution = () -> {
	};
	private int prepared;
	private DelegatingDataSource dataSource;
	private TransactionTemplate transaction;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() {
		final var raw = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA",
				"");
		new JdbcTemplate(raw).execute("CREATE TABLE ITEMS (ID INT PRIMARY KEY)");
		dataSource = new DelegatingDataSource(raw) {
			@Override
			public Connection getConnection() throws SQLException {
				final Connection connection = super.getConnection();
				return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							try {
								final Object result = method.invoke(connection, args);
								if (!(result instanceof Statement statement)) {
									return result;
								}
								prepared++;
								return Proxy.newProxyInstance(Statement.class.getClassLoader(),
										new Class<?>[] { PreparedStatement.class },
										(statementProxy, called, values) -> {
											try {
												if (called.getName().startsWith("execute")) {
													executedTimeouts.add(statement.getQueryTimeout());
													final Object value = called.invoke(statement, values);
													afterExecution.run();
													return value;
												}
												return called.invoke(statement, values);
											} catch (final InvocationTargetException failure) {
												throw failure.getCause();
											}
										});
							} catch (final InvocationTargetException failure) {
								throw failure.getCause();
							}
						});
			}
		};
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		transaction.setTimeout(30);
		jdbc = SqlappJdbcSpring.builder(dataSource).queryTimeout(12).build();
	}

	private ConnectionHolder holder() {
		return (ConnectionHolder) TransactionSynchronizationManager.getResource(dataSource);
	}

	@Test
	void springDeadlineAndExplicitTimeoutUseTheShortestValue() {
		transaction.executeWithoutResult(status -> {
			holder().setTimeoutInSeconds(9);
			jdbc.sql("SELECT 1").query(Integer.class).single();
			assertTrue(executedTimeouts.getLast() > 0 && executedTimeouts.getLast() <= 9);
			jdbc.sql("SELECT 1").queryTimeout(2).query(Integer.class).single();
			assertEquals(2, executedTimeouts.getLast());
			jdbc.sql("SELECT 1").queryTimeout(60).query(Integer.class).single();
			assertTrue(executedTimeouts.getLast() > 0 && executedTimeouts.getLast() <= 9);
		});
	}

	@Test
	void springDeadlineIsReevaluatedForEveryExecuteBatch() {
		transaction.executeWithoutResult(status -> {
			holder().setTimeoutInSeconds(9);
			afterExecution = () -> holder().setTimeoutInSeconds(2);
			jdbc.sql("INSERT INTO ITEMS VALUES (/*id*/0)").batchUpdate(List.of(Map.of("id", 1), Map.of("id", 2)), 1);
			assertEquals(2, executedTimeouts.size());
			assertTrue(executedTimeouts.getFirst() > 2 && executedTimeouts.getFirst() <= 9);
			assertTrue(executedTimeouts.getLast() > 0 && executedTimeouts.getLast() <= 2);
		});
	}

	@Test
	void expiredSpringTransactionFailsBeforeCreatingAStatement() {
		assertThrows(RuntimeException.class, () -> transaction.executeWithoutResult(status -> {
			holder().setTimeoutInMillis(-1);
			jdbc.sql("SELECT 1").query(Integer.class).single();
		}));
		assertEquals(0, prepared);
		assertTrue(executedTimeouts.isEmpty());
	}
}
