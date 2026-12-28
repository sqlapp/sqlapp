/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mariadb.MariaDBContainer;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcMariaDbTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers
				.configure(new MariaDBContainer("mariadb:11.8").withUrlParam("useCursorFetch", "true")));
	}

	/** ON DUPLICATE KEY UPDATE cannot be limited to one of several keys. */
	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteException e = assertThrows(WriteException.class,
				() -> client.merge(new Emp(null, "U1", "a"), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
	}

	@dev.sqlapp.jdbc.client.DbTable("JC_MDB_TOKEN")
	public static class TokenItem {
		@dev.sqlapp.jdbc.client.DbId
		@dev.sqlapp.jdbc.client.DbColumn(length = 20, nullable = dev.sqlapp.jdbc.client.DbNullability.NOT_NULL)
		public String code;
		@dev.sqlapp.jdbc.client.DbColumn(length = 50)
		public String name;
		@dev.sqlapp.jdbc.client.DbGenerated
		@dev.sqlapp.jdbc.client.DbColumn(length = 36, defaultValue = "UUID()")
		public String token;

		public TokenItem() {
		}

		TokenItem(final String code, final String name, final String token) {
			this.code = code;
			this.name = name;
			this.token = token;
		}
	}

	@Test
	void mergeReturnGeneratedValuesOnSinglePkTable() throws Exception {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE IF NOT EXISTS JC_MDB_TOKEN ("
					+ "CODE VARCHAR(20) NOT NULL PRIMARY KEY, "
					+ "NAME VARCHAR(50), "
					+ "TOKEN VARCHAR(36) NOT NULL DEFAULT (UUID()))");
		}
		final var catalog = (dev.sqlapp.data.schemas.Catalog) dev.sqlapp.jdbc.client.SchemaDeclaration.builder()
				.declare(TokenItem.class).database("MariaDB", 11, 8)
				.nameCase(dev.sqlapp.jdbc.client.SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		final var mdbClient = dev.sqlapp.jdbc.client.SqlappJdbcClient.builder(dataSource).schema(catalog)
				.register(TokenItem.class).build();
		final WriteOptions returning = WriteOptions.defaults().returnGeneratedValues();

		final TokenItem inserted = new TokenItem("K1", "first", null);
		final var insResult = mdbClient.merge(inserted, returning);
		org.junit.jupiter.api.Assertions.assertNotNull(inserted.token);
		assertEquals(java.util.Map.of("TOKEN", inserted.token), insResult.generatedValuesOf(inserted));

		final TokenItem updated = new TokenItem("K1", "second", null);
		final var updResult = mdbClient.merge(updated, returning);
		assertEquals(inserted.token, updated.token);
		assertEquals(java.util.Map.of("TOKEN", inserted.token), updResult.generatedValuesOf(updated));

		// No-op update (identical values): MariaDB 10.5+ ON DUPLICATE KEY UPDATE ... RETURNING still returns the row.
		final TokenItem noop = new TokenItem("K1", "second", null);
		final var noopResult = mdbClient.merge(noop, returning);
		assertEquals(inserted.token, noop.token);
		assertEquals(java.util.Map.of("TOKEN", inserted.token), noopResult.generatedValuesOf(noop));
	}
}
