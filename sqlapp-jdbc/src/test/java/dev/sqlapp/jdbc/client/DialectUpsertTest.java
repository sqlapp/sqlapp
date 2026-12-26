/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.jdbc.client.WriteEntities.OrderLine;

/**
 * Native UPSERT strategy per dialect version, and the SQL each strategy sends.
 * SQL of other products is captured on an H2 connection where it fails to run;
 * no external database is contacted.
 */
class DialectUpsertTest {

	private static Dialect dialect(final String product, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(product, major, minor);
	}

	private TestDatabase database;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	@Test
	void strategiesFollowVersionBoundaries() {
		assertEquals(null, dialect("H2", 1, 4).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("H2", 2, 3).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT,
				dialect("HSQL Database Engine", 2, 7).getNativeUpsertStrategy());
		assertEquals(null, dialect("PostgreSQL", 9, 4).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_CONFLICT, dialect("PostgreSQL", 9, 5).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_CONFLICT, dialect("PostgreSQL", 14, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("PostgreSQL", 16, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_DUPLICATE_KEY, dialect("MySQL", 8, 0).getNativeUpsertStrategy());
		assertEquals(null, dialect("Oracle", 9, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("Oracle", 19, 0).getNativeUpsertStrategy());
		assertEquals(null, dialect("Microsoft SQL Server", 9, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT,
				dialect("Microsoft SQL Server", 16, 0).getNativeUpsertStrategy());
		assertTrue(dialect("Microsoft SQL Server", 16, 0).requiresSessionSettingForExplicitIdentityValues());
		assertFalse(dialect("H2", 2, 3).requiresSessionSettingForExplicitIdentityValues());

		assertFalse(dialect("H2", 1, 4).supportsMergeReturningResultSet());
		assertTrue(dialect("H2", 2, 3).supportsMergeReturningResultSet());
		assertFalse(dialect("HSQL Database Engine", 2, 7).supportsMergeReturningResultSet());
		assertFalse(dialect("PostgreSQL", 9, 4).supportsMergeReturningResultSet());
		assertTrue(dialect("PostgreSQL", 9, 5).supportsMergeReturningResultSet());
		assertTrue(dialect("PostgreSQL", 14, 0).supportsMergeReturningResultSet());
		assertTrue(dialect("PostgreSQL", 15, 0).supportsMergeReturningResultSet());
		assertTrue(dialect("PostgreSQL", 16, 0).supportsMergeReturningResultSet());
		assertTrue(dialect("PostgreSQL", 15, 0).requiresNamedConstraintForMergeReturning());
		assertTrue(dialect("PostgreSQL", 16, 0).requiresNamedConstraintForMergeReturning());
		assertTrue(dialect("PostgreSQL", 17, 0).supportsMergeReturningResultSet());
		assertFalse(dialect("PostgreSQL", 17, 0).requiresNamedConstraintForMergeReturning());
		assertTrue(dialect("PostgreSQL", 18, 0).supportsMergeReturningResultSet());
		assertFalse(dialect("MySQL", 8, 0).supportsMergeReturningResultSet());
		assertFalse(dialect("Oracle", 19, 0).supportsMergeReturningResultSet());
		assertFalse(dialect("Microsoft SQL Server", 9, 0).supportsMergeReturningResultSet());
		assertTrue(dialect("Microsoft SQL Server", 16, 0).supportsMergeReturningResultSet());
	}

	private String upsertSql(final Dialect dialect) {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).dialect(dialect)
				.schema(WriteFixture.orderLine()).register(OrderLine.class).build();
		database.preparedSql.clear();
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.merge(new OrderLine(1, 1, "a", 1)));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason(), e.getMessage());
		assertEquals(1, database.preparedSql.size());
		return database.preparedSql.get(0);
	}

	@Test
	void nativeSqlPerStrategy() {
		final String postgres95 = upsertSql(dialect("PostgreSQL", 9, 5));
		assertTrue(postgres95.contains("ON CONFLICT ON CONSTRAINT pk_order_line"), postgres95);
		final String postgres16 = upsertSql(dialect("PostgreSQL", 16, 0));
		assertTrue(postgres16.startsWith("MERGE INTO order_line"), postgres16);
		final String mysql = upsertSql(dialect("MySQL", 8, 0));
		assertTrue(mysql.contains("ON DUPLICATE KEY"), mysql);
		final String oracle = upsertSql(dialect("Oracle", 19, 0));
		assertTrue(oracle.startsWith("MERGE INTO") && oracle.contains("DUAL"), oracle);
		final String sqlServer = upsertSql(dialect("Microsoft SQL Server", 16, 0));
		assertTrue(sqlServer.contains("HOLDLOCK"), sqlServer);
		for (final String sql : List.of(postgres95, postgres16, mysql, oracle, sqlServer)) {
			assertFalse(sql.contains("SELECT COUNT"), sql);
		}
	}

	@Test
	void returningSqlPerDialect() {
		final String pg95 = returningUpsertSql(dialect("PostgreSQL", 9, 5));
		assertTrue(pg95.contains("ON CONFLICT ON CONSTRAINT uk_employee_code"), pg95);
		assertTrue(pg95.endsWith("RETURNING id") || pg95.endsWith("RETURNING \"id\""), pg95);

		final String pg16 = returningUpsertSql(dialect("PostgreSQL", 16, 0));
		assertTrue(pg16.contains("ON CONFLICT ON CONSTRAINT uk_employee_code"), pg16);
		assertTrue(pg16.endsWith("RETURNING id") || pg16.endsWith("RETURNING \"id\""), pg16);

		final String pg17 = returningUpsertSql(dialect("PostgreSQL", 17, 0));
		assertTrue(pg17.startsWith("MERGE INTO employee"), pg17);
		assertTrue(pg17.endsWith("RETURNING target_.id") || pg17.endsWith("RETURNING target_.\"id\""), pg17);

		final String sqlServer = returningUpsertSql(dialect("Microsoft SQL Server", 16, 0));
		assertTrue(sqlServer.contains("SET NOCOUNT ON;"), sqlServer);
		assertTrue(sqlServer.contains("DECLARE @sqlapp_out TABLE"), sqlServer);
		assertTrue(sqlServer.contains("HOLDLOCK"), sqlServer);
		assertTrue(sqlServer.contains("OUTPUT INSERTED.id INTO @sqlapp_out;")
				|| sqlServer.contains("OUTPUT INSERTED.[id] INTO @sqlapp_out;"), sqlServer);
		assertTrue(sqlServer.endsWith("SELECT id FROM @sqlapp_out;")
				|| sqlServer.endsWith("SELECT [id] FROM @sqlapp_out;"), sqlServer);
	}

	private String returningUpsertSql(final Dialect dialect) {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).dialect(dialect)
				.schema(WriteFixture.employee()).register(WriteEntities.Employee.class).build();
		database.preparedSql.clear();
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.merge(new WriteEntities.Employee(null, "E1", "Alice", 1, "x"),
						WriteOptions.defaults().matchKey("code").returnGeneratedValues()));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason(), e.getMessage());
		assertEquals(1, database.preparedSql.size());
		return database.preparedSql.get(0);
	}

	@Test
	void insertOrUpdateRefusesNonPrimaryKeyMatchAndPartialUpdateColumns() {
		final Dialect insertOrUpdate = new Dialect(() -> null) {
			private static final long serialVersionUID = 1L;

			@Override
			public NativeUpsertStrategy getNativeUpsertStrategy() {
				return NativeUpsertStrategy.INSERT_OR_UPDATE;
			}
		};
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).dialect(insertOrUpdate)
				.schema(WriteFixture.employee()).register(WriteEntities.Employee.class).build();
		database.preparedSql.clear();
		final WriteException nonPk = assertThrows(WriteException.class,
				() -> jdbc.merge(new WriteEntities.Employee(null, "E1", "Alice", 1, "x"),
						WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, nonPk.getReason(), nonPk.getMessage());
		assertTrue(nonPk.getMessage().contains("primary key only"), nonPk.getMessage());
		assertEquals(0, database.preparedSql.size());

		final WriteException partial = assertThrows(WriteException.class,
				() -> jdbc.merge(new WriteEntities.Employee(1L, "E1", "Alice", 1, "x"),
						WriteOptions.defaults().updateColumns("name")));
		assertEquals(WriteException.Reason.UNSUPPORTED, partial.getReason(), partial.getMessage());
		assertTrue(partial.getMessage().contains("updateColumns"), partial.getMessage());
		assertEquals(0, database.preparedSql.size());
	}
}
