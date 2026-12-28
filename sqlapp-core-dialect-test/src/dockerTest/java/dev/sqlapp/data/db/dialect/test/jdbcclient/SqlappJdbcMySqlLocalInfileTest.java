/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.mysql.MySQLContainer;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/** MySQL with LOAD DATA LOCAL INFILE allowed by the server and the driver. */
class SqlappJdbcMySqlLocalInfileTest extends SqlappJdbcMySqlTest {

	@Override
	@BeforeAll
	void startContainer() throws Exception {
		final var server = new MySQLContainer("mysql:8.4").withUrlParam("useCursorFetch", "true")
				.withUrlParam("allowLoadLocalInfile", "true");
		server.withCommand("--local-infile=1");
		start(ReusableTestcontainers.configure(server));
	}

	@Override
	boolean directLoad() {
		return true;
	}
}
