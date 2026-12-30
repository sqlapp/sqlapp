/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbCreateRoleFactory;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbDropRoleFactory;
import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class MariadbRoleTest {
	private static Dialect dialect(final int major, final int minor, final Integer patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	@Test
	void versionBoundariesAndNumericVariantsSelectNativeFactories() {
		for (final int[] v : new int[][] { {10,0,5}, {10,1,0}, {10,1,1}, {10,2,0}, {10,2,7},
				{10,3,0}, {10,5,0}, {11,4,0}, {11,8,0}, {12,1,0} }) {
			final var resolved = dialect(v[0], v[1], v[2]);
			for (final var d : List.of(resolved, DialectHolder.getDialect(resolved, MySqlTinyInt1Mapping.NUMERIC))) {
				assertInstanceOf(MariadbRole10_05Reader.class, d.getCatalogReader().getRoleReader());
				final var r = d.createSqlFactoryRegistry();
				assertEquals(MariadbCreateRoleFactory.class, r.getSqlFactory(new Role("r"), SqlType.CREATE).getClass());
				assertEquals(MariadbDropRoleFactory.class, r.getSqlFactory(new Role("r"), SqlType.DROP).getClass());
			}
		}
		for (final var d : List.of(dialect(10, 0, 4), dialect(10, 0, null))) {
			assertNull(d.getCatalogReader().getRoleReader());
			for (final var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(UnsupportedOperationException.class, () -> d.createSqlFactoryRegistry().createSqlRequired(new Role("r"), type));
		}
	}

	@Test
	void quotesRawHostlessNamesAndPreservesXmlWithoutMutatingTheModel() throws Exception {
		final var registry = dialect(11, 8, 0).createSqlFactoryRegistry();
		for (final String name : List.of("select", "O'Reilly`Role", "role@host", "日本語", "r`; DROP ROLE other; --")) {
			final var role = new Role(name);
			final String xml = role.asXml();
			final Role restored = SchemaUtils.readXml(new StringReader(xml));
			final String quoted = "`" + name.replace("`", "``") + "`";
			assertEquals("CREATE ROLE " + quoted + " WITH ADMIN CURRENT_USER",
					registry.createSqlRequired(restored, SqlType.CREATE).getFirst().getSqlText());
			assertEquals("DROP ROLE " + quoted, registry.createSqlRequired(restored, SqlType.DROP).getFirst().getSqlText());
			assertEquals(xml, role.asXml());
			assertEquals(xml, restored.asXml());
		}
	}

	@Test
	void rejectsMissingReservedNamesAndAmbiguousGrantability() {
		final var registry = dialect(12, 1, 0).createSqlFactoryRegistry();
		for (final String name : new String[] {null, "", " ", "PUBLIC", "public", "NONE", "none", "a\0b"})
			for (final var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(new Role(name), type));
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(new Role("r").setGrantable(true), SqlType.CREATE));
		assertEquals("DROP ROLE `r`", registry.createSqlRequired(new Role("r").setGrantable(true), SqlType.DROP).getFirst().getSqlText());
	}

	@Test
	void existingReaderFetchesAllRolesWithOneQuery() {
		final int[] queries = {0};
		final var reader = new MariadbRole10_05Reader(dialect(10, 0, 5)) {
			@Override protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext p,
					final ResultSetNextHandler handler) {
				queries[0]++;
				final String sql = node.eval(p).getSql();
				assertTrue(sql.contains("mysql.user"));
				assertTrue(sql.contains("u.is_role='Y'"));
				assertFalse(sql.contains("SELECT *"));
				try {
					for (int i=0; i<50; i++) {
						final String name = "Role`" + i;
						handler.handleResultSetNext(new ExResultSet(null) {
							@Override public String getString(final String column) { return name; }
						});
					}
				} catch (final SQLException e) { throw new IllegalStateException(e); }
				return null;
			}
		};
		final var roles = reader.doGetAll(null, new ParametersContext(), new ProductVersionInfo());
		assertEquals(50, roles.size());
		for (int i=0; i<50; i++) assertEquals("Role`"+i, roles.get(i).getName());
		assertEquals(1, queries[0]);
	}
}
