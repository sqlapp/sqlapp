/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class MariadbTablePrivilegeTest {
	private static Dialect dialect(final int major, final int minor, final int patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	private static ExResultSet row(final String tablePrivileges, final String columnPrivileges,
			final String user, final String host, final String role) {
		final Map<String, String> values = new HashMap<>();
		values.put("Db", "other`app"); values.put("Table_name", "select.table"); values.put("Column_name", "c`1");
		values.put("Table_priv", tablePrivileges); values.put("Column_priv", columnPrivileges);
		values.put("User", user); values.put("Host", host); values.put("is_role", role);
		return new ExResultSet(null) {
			@Override public String getString(final String name) { return values.get(name); }
		};
	}

	private static ObjectPrivilege object(final String privilege) {
		return new ObjectPrivilege().setSchemaName("other`app").setObjectName("select.table")
				.setPrivilege(privilege).setGranteeName("'O''Reilly`reader'@'10.%'");
	}

	private static ColumnPrivilege column(final String privilege) {
		return new ColumnPrivilege().setSchemaName("other`app").setObjectName("select.table")
				.setColumnName("c`1").setPrivilege(privilege).setGranteeName("'O''Reilly`reader'@'10.%'");
	}

	@Test
	void registersNativeFactoriesAndReadersAcrossVersions() {
		for (final int[] v : new int[][] { {10,0,0}, {10,0,5}, {10,1,1}, {10,2,0}, {10,3,0}, {10,5,0}, {11,8,0}, {12,1,0} }) {
			final var d = dialect(v[0], v[1], v[2]);
			assertInstanceOf(MariadbObjectPrivilegeReader.class, d.getCatalogReader().getObjectPrivilegeReader());
			assertInstanceOf(MariadbColumnPrivilegeReader.class, d.getCatalogReader().getColumnPrivilegeReader());
			final var r = d.createSqlFactoryRegistry();
			assertEquals("GRANT SELECT ON `other``app`.`select.table` TO `O'Reilly``reader`@`10.%`",
					r.createSqlRequired(object("SELECT"), SqlType.GRANT).getFirst().getSqlText());
			assertEquals("REVOKE UPDATE (`c``1`) ON `other``app`.`select.table` FROM `O'Reilly``reader`@`10.%`",
					r.createSqlRequired(column("UPDATE"), SqlType.REVOKE).getFirst().getSqlText());
		}
		final var legacy = dialect(10, 0, 4).createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class,
				() -> legacy.createSqlRequired(object("SELECT").setGrantee(new Role("r")), SqlType.GRANT));
	}

	@Test
	void preservesNativePrivilegeSetsAccountsAndGrantOnlyRows() throws Exception {
		final var reader = new MariadbObjectPrivilegeReader(dialect(11, 8, 0));
		final var privileges = reader.createPrivileges(row("Select,Update,Grant", "", "O'Reilly`reader", "10.%", "N"));
		assertEquals(2, privileges.size());
		for (final var p : privileges) {
			assertTrue(p.isGrantable()); assertFalse(p.isHierarchy());
			assertEquals("'O''Reilly`reader'@'10.%'", p.getGranteeName());
			final String xml = p.asXml();
			final ObjectPrivilege restored = SchemaUtils.readXml(new StringReader(xml));
			final var sql = dialect(11, 8, 0).createSqlFactoryRegistry().createSqlRequired(restored, SqlType.GRANT);
			assertTrue(sql.getFirst().getSqlText().endsWith("WITH GRANT OPTION"));
			assertEquals(xml, p.asXml());
		}
		final var grantOnly = reader.createPrivileges(row("Grant", "Select", "reader", "%", "N")).getFirst();
		assertEquals("GRANT OPTION", grantOnly.getPrivilege()); assertFalse(grantOnly.isGrantable());
		assertTrue(reader.createPrivileges(row("", "Select", "reader", "%", "N")).isEmpty());
		assertEquals("''@'%'", reader.createPrivileges(row("Select", "", "", "%", "N")).getFirst().getGranteeName());
		assertEquals("DELETE HISTORY", reader.createPrivileges(row("Delete versioning rows", "", "r", "%", "N"))
				.getFirst().getPrivilege());
		assertTrue(dialect(10, 3, 39).createSqlFactoryRegistry().createSqlRequired(
				reader.createPrivileges(row("Delete versioning rows", "", "r", "%", "N")).getFirst(), SqlType.GRANT)
				.getFirst().getSqlText().startsWith("GRANT DELETE HISTORY ON "));
	}

	@Test
	void preservesRoleIdentityAndTableWideColumnGrantOption() throws Exception {
		final var d = dialect(11, 8, 0);
		final var rows = new MariadbColumnPrivilegeReader(d).createPrivileges(row("Grant", "Select,Update", "reader`role", "", "Y"));
		assertEquals(2, rows.size());
		for (final var p : rows) {
			assertTrue(p.isGrantable());
			assertEquals("ROLE", p.getSpecifics().get("GRANTEE_KIND"));
			final ColumnPrivilege restored = SchemaUtils.readXml(new StringReader(p.asXml()));
			final String sql = d.createSqlFactoryRegistry().createSqlRequired(restored, SqlType.GRANT).getFirst().getSqlText();
			assertTrue(sql.startsWith("-- WARNING:"));
			assertTrue(sql.endsWith("TO `reader``role` WITH GRANT OPTION"));
		}
		final var plain = new MariadbColumnPrivilegeReader(d).createPrivileges(row("Select", "Update", "r", "%", "N"));
		assertFalse(plain.getFirst().isGrantable());
		final var publicGrant = new MariadbObjectPrivilegeReader(d).createPrivileges(row("Select", "", "PUBLIC", "", "Y")).getFirst();
		assertTrue(d.createSqlFactoryRegistry().createSqlRequired(publicGrant, SqlType.GRANT).getFirst().getSqlText().endsWith("TO `PUBLIC`"));
	}

	@Test
	void rejectsUnsupportedScopesStatesAndUnresolvedMetadata() {
		final var r = dialect(11, 8, 0).createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(column("DELETE"), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(column("GRANT OPTION"), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(object("SELECT; DROP TABLE x"), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(object("SELECT").setSchemaName(null), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(column("SELECT").setColumnName(null), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(object("SELECT").setState(PrivilegeState.Revoke), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> r.createSqlRequired(object("SELECT").setGranteeName("ambiguous"), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> dialect(10, 2, 7).createSqlFactoryRegistry().createSqlRequired(object("DELETE HISTORY"), SqlType.GRANT));
		final var objects = new MariadbObjectPrivilegeReader(dialect(11, 8, 0));
		final var columns = new MariadbColumnPrivilegeReader(dialect(11, 8, 0));
		for (final var invalid : List.of(row("Unknown", "Select", "r", "%", "N"), row("Select", "Select", "r", "%", null)))
			assertThrows(IllegalArgumentException.class, () -> objects.createPrivileges(invalid));
		assertThrows(IllegalArgumentException.class, () -> columns.createPrivileges(row(null, "Select", "r", "%", "N")));
		assertThrows(IllegalArgumentException.class, () -> columns.createPrivileges(row("", "Grant", "r", "%", "N")));
	}

	@Test
	void metadataQueriesAreBatchedAndVersionSpecific() {
		final int[] objectQueries = {0}; final int[] columnQueries = {0};
		final var objects = new MariadbObjectPrivilegeReader(dialect(11, 8, 0)) {
			@Override protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext p,
					final ResultSetNextHandler handler) {
				objectQueries[0]++;
				final String sql = node.eval(p).getSql();
				assertTrue(sql.contains("mysql.tables_priv")); assertFalse(sql.contains("SELECT *"));
				assertEquals(objectQueries[0] > 1, sql.contains("mysql.user"));
				try { for (int i=0; i<50; i++) handler.handleResultSetNext(row("Select", "", "r"+i, "%", "N")); }
				catch (final SQLException e) { throw new IllegalStateException(e); }
				return null;
			}
		};
		final var columns = new MariadbColumnPrivilegeReader(dialect(11, 8, 0)) {
			@Override protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext p,
					final ResultSetNextHandler handler) {
				columnQueries[0]++;
				final String sql = node.eval(p).getSql();
				assertTrue(sql.contains("mysql.columns_priv")); assertTrue(sql.contains("JOIN mysql.tables_priv"));
				assertEquals(columnQueries[0] > 1, sql.contains("mysql.user"));
				try { for (int i=0; i<50; i++) handler.handleResultSetNext(row("Grant", "Select", "r"+i, "%", "N")); }
				catch (final SQLException e) { throw new IllegalStateException(e); }
				return null;
			}
		};
		for (final int patch : List.of(4,5)) {
			final var version = new ProductVersionInfo().setMajorVersion(10).setMinorVersion(0).setRevision(patch);
			assertEquals(50, objects.doGetAll(null, new ParametersContext(), version).size());
			assertEquals(50, columns.doGetAll(null, new ParametersContext(), version).size());
		}
		assertEquals(2, objectQueries[0]); assertEquals(2, columnQueries[0]);
	}
}
