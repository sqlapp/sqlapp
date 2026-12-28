/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A failed getConnection() must follow the configured release policy. */
class ConnectionAcquisitionFailureTest {
	private final SQLException failure = new SQLException("no connection");

	private final DataSource source = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
				if (method.getName().equals("getConnection"))
					throw failure;
				throw new AssertionError(method.getName());
			});

	private final List<String> calls = new ArrayList<>();

	@ParameterizedTest
	@CsvSource({ "true,false,release", "true,true,close", "false,false,release", "false,true,close" })
	void usesTheSelectedHandler(boolean transactional, boolean closeDataSource, String expected) {
		var command = command(transactional, closeDataSource);

		var thrown = assertThrows(RuntimeException.class, command::run);

		assertSame(failure, thrown.getCause());
		assertEquals(List.of(expected), calls);
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void keepsTheConnectionFailureWhenTheHandlerFails(boolean transactional) {
		var command = command(transactional, false);
		var cleanupFailure = new SQLException("release failed");
		command.setReleaseConnectionHandler((dataSource, connection) -> {
			throw cleanupFailure;
		});

		var thrown = assertThrows(RuntimeException.class, command::run);

		assertSame(failure, thrown.getCause());
		assertArrayEquals(new Throwable[] { cleanupFailure }, failure.getSuppressed());
	}

	private AbstractDataSourceCommand command(boolean transactional, boolean closeDataSource) {
		var command = new AbstractDataSourceCommand() {
			@Override
			protected void doRun() {
				if (transactional)
					execute(source, connection -> fail("must not run"));
				else
					executeNoTranAndClose(source, connection -> fail("must not run"));
			}
		};
		command.setCloseDataSource(closeDataSource);
		command.setReleaseConnectionHandler((dataSource, connection) -> {
			assertSame(source, dataSource);
			assertNull(connection);
			calls.add("release");
		});
		command.setReleaseConnectionAndCloseDataSourceHandler((dataSource, connection) -> {
			assertSame(source, dataSource);
			assertNull(connection);
			calls.add("close");
		});
		return command;
	}
}
