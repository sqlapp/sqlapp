/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.jdbc.client.ImportError;
import com.sqlapp.jdbc.client.ImportRoute;
import com.sqlapp.jdbc.client.ImportValidationException;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcInformixTest extends FileImportServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		final String image = System.getProperty("sqlapp.test.informix.image",
				"icr.io/informix/informix-developer-database:14.10.FC9W1DE");
		final GenericContainer<?> server = ReusableTestcontainers
				.configure(new GenericContainer<>(DockerImageName.parse(image)).withPrivilegedMode(true)
						.withEnv("LICENSE", "accept").withEnv("STORAGE", "local").withEnv("SIZE", "small")
						.withExposedPorts(9088)
						.waitingFor(Wait.forLogMessage(".*'sysadmin' database built successfully.*\\n", 1)
								.withStartupTimeout(Duration.ofMinutes(4))));
		ReusableTestcontainers.start(server);
		final String urlTemplate = "jdbc:informix-sqli://localhost:" + server.getMappedPort(9088)
				+ "/%s:INFORMIXSERVER=informix;DELIMIDENT=Y;DB_LOCALE=en_us.utf8;CLIENT_LOCALE=en_us.utf8";
		try (Connection connection = connect(urlTemplate.formatted("sysmaster"));
				Statement statement = connection.createStatement()) {
			try {
				statement.execute("DROP DATABASE jc_test");
			} catch (final SQLException ignore) {
				// First run.
			}
			statement.execute("CREATE DATABASE jc_test WITH LOG");
		}
		start(server, urlTemplate.formatted("jc_test"), "informix", "in4mix");
	}

	private static Connection connect(final String url) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
		while (true) {
			try {
				return DriverManager.getConnection(url, "informix", "in4mix");
			} catch (final SQLException e) {
				if (System.nanoTime() > deadline) {
					throw e;
				}
				Thread.sleep(1000);
			}
		}
	}

	/** Informix DATETIME YEAR TO FRACTION(5) has 5 fractional digits. */
	@Override
	@Test
	void crudRoundTrip() {
		final Emp emp = new Emp(null, "C1", "日本語");
		emp.hiredAt = emp.hiredAt.withNano(123450000);
		client.insert(emp);
		assertNotNull(emp.id);
		final Emp read = find("C1");
		assertEquals(emp.id, read.id);
		assertEquals("日本語", read.name);
		assertEquals(0, emp.salary.compareTo(read.salary));
		assertEquals(emp.hiredAt, read.hiredAt);
		read.name = "changed";
		client.update(read, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(read, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));
	}

	/**
	 * Non-ANSI Informix databases truncate VARCHAR values instead of rejecting
	 * them.
	 */
	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteOptions byCode = WriteOptions.defaults().matchKey("code");
		final Emp emp = new Emp(null, "U1", null);
		emp.deptId = null;
		emp.salary = null;
		emp.hiredAt = null;
		client.merge(emp, byCode);
		final Emp inserted = find("U1");
		assertNotNull(inserted.id);
		assertNull(inserted.salary);
		client.merge(new Emp(null, "U1", "filled"), byCode);
		final Emp filled = find("U1");
		assertEquals(inserted.id, filled.id);
		assertEquals("filled", filled.name);
		assertEquals(1, filled.deptId);
		client.merge(emp, byCode);
		assertNull(find("U1").deptId);
		assertNull(find("U1").hiredAt);
	}

	@Override
	ImportRoute defaultRoute() {
		return ImportRoute.STAGING;
	}

	@Override
	boolean directLoad() {
		return false;
	}

	@Override
	boolean ignoresCase() {
		return false;
	}

	/** The sixth fraction digit would be cut off without an error. */
	@Override
	@Test
	void importInsertsTypedValues() {
		final var e = assertThrows(ImportValidationException.class,
				() -> importing(client, "code,hiredAt\nFA1,2026-01-02 03:04:05.123456\n").insert());
		assertEquals(ImportError.Code.OUT_OF_RANGE, e.getReport().getErrors().get(0).code());
		importing(client, "code,name,salary,hiredAt\nFA1,\u65E5\u672C\u8A9E,1234.50,2026-01-02 03:04:05.12345\n")
				.insert();
		final Emp emp = find("FA1");
		assertEquals("\u65E5\u672C\u8A9E", emp.name);
		assertEquals(0, new java.math.BigDecimal("1234.50").compareTo(emp.salary));
		assertEquals(java.time.LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123450000), emp.hiredAt);
	}
}
