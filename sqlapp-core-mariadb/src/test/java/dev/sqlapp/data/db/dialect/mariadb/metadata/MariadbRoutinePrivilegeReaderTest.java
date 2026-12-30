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
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class MariadbRoutinePrivilegeReaderTest {
	private static Dialect dialect(final int major, final int minor, final int patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	private static ExResultSet row(final String kind, final String user, final String host,
			final String role, final String privileges) {
		final Map<String, String> values = new HashMap<>();
		values.put("Db", "other`app");
		values.put("Routine_name", "same`name");
		values.put("Routine_type", kind);
		values.put("User", user);
		values.put("Host", host);
		values.put("is_role", role);
		values.put("Proc_priv", privileges);
		return new ExResultSet(null) {
			@Override
			public String getString(final String name) {
				return values.get(name);
			}
		};
	}

	@Test
	void registersReadersAndFactoriesWithoutEnablingUnrelatedFeatures() {
		for (final int[] version : new int[][] { { 10, 0, 0 }, { 10, 0, 5 }, { 10, 2, 0 }, { 10, 2, 7 },
				{ 10, 3, 0 }, { 10, 5, 0 }, { 11, 4, 0 }, { 11, 5, 0 }, { 11, 8, 0 }, { 12, 1, 0 } }) {
			final var d = dialect(version[0], version[1], version[2]);
			assertInstanceOf(MariadbRoutinePrivilegeReader.class, d.getCatalogReader().getRoutinePrivilegeReader());
			final var registry = d.createSqlFactoryRegistry();
			final var p = new RoutinePrivilege().setSchemaName("app").setObjectName("f").setPrivilege("EXECUTE")
					.setGrantee(new Role("reader`role"));
			p.getSpecifics().put("ROUTINE_KIND", "FUNCTION");
			if (version[0] == 10 && version[1] == 0 && version[2] < 5) {
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(p, SqlType.GRANT));
				p.setGranteeName("'reader'@'%'");
				assertEquals("GRANT EXECUTE ON FUNCTION `app`.`f` TO `reader`@`%`",
						registry.createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText());
				continue;
			}
			assertEquals("GRANT EXECUTE ON FUNCTION `app`.`f` TO `reader``role`",
					registry.createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText());
			assertEquals("REVOKE EXECUTE ON FUNCTION `app`.`f` FROM `reader``role`",
					registry.createSqlRequired(p, SqlType.REVOKE).getFirst().getSqlText());
		}
		assertFalse(dialect(10, 2, 7).supportsSequence());
		assertNull(DialectResolver.getInstance().getDialect("MariaDB", 5, 5, 0).getCatalogReader().getRoutinePrivilegeReader());
	}

	@Test
	void preservesKindsAccountsGrantOptionsAndRoleIdentityThroughXml() throws Exception {
		final var d = dialect(11, 8, 0);
		final var reader = new MariadbRoutinePrivilegeReader(d);
		final var catalog = new Catalog();
		for (final String kind : List.of("FUNCTION", "PROCEDURE", "PACKAGE", "PACKAGE BODY")) {
			for (final String host : List.of("%", "localhost")) {
				final var privileges = reader.createPrivileges(row(kind, "O'Reilly`reader", host, "N", "Execute,Alter Routine,Grant"));
				assertEquals(2, privileges.size());
				for (final var p : privileges) {
					assertEquals(kind + ":same`name", p.getSpecificName());
					assertTrue(p.isGrantable());
					assertTrue(d.createSqlFactoryRegistry().createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText()
							.endsWith("TO `O'Reilly``reader`@`" + host + "` WITH GRANT OPTION"));
					catalog.getRoutinePrivileges().add(p);
				}
			}
			final var role = reader.createPrivileges(row(kind, "reader`role", "", "Y", "Execute")).getFirst();
			final RoutinePrivilege restored = SchemaUtils.readXml(new StringReader(role.asXml()));
			assertEquals("ROLE", restored.getSpecifics().get("GRANTEE_KIND"));
			assertTrue(d.createSqlFactoryRegistry().createSqlRequired(restored, SqlType.GRANT).getFirst().getSqlText()
					.endsWith("TO `reader``role`"));
			catalog.getRoutinePrivileges().add(role);
		}
		assertEquals(20, catalog.getRoutinePrivileges().size());
		final var grantOnly = reader.createPrivileges(row("FUNCTION", "reader", "%", "N", "Grant")).getFirst();
		assertEquals("GRANT OPTION", grantOnly.getPrivilege());
		assertFalse(grantOnly.isGrantable());
		assertTrue(reader.createPrivileges(row("FUNCTION", "reader", "%", "N", "")).isEmpty());
		assertEquals("''@'%'", reader.createPrivileges(row("FUNCTION", "", "%", "N", "Execute")).getFirst().getGranteeName());
	}

	@Test
	void rejectsUnknownPrivilegesKindsAndUnresolvedGrantees() {
		final var reader = new MariadbRoutinePrivilegeReader(dialect(11, 8, 0));
		for (final var invalid : List.of(row("FUNCTION", "r", "%", "N", "unknown"),
				row("UNKNOWN", "r", "%", "N", "Execute"), row("FUNCTION", "r", "", null, "Execute"),
				row("FUNCTION", "r", "%", "Y", "Execute")))
			assertThrows(IllegalArgumentException.class, () -> reader.createPrivileges(invalid));
		final var d = dialect(11, 8, 0);
		final var p = new RoutinePrivilege().setSchemaName("app").setObjectName("f").setPrivilege("EXECUTE")
				.setGrantee(new Role("role"));
		p.getSpecifics().put("ROUTINE_KIND", "FUNCTION");
		for (final String invalid : List.of("USER", "unknown")) {
			p.getSpecifics().put("GRANTEE_KIND", invalid);
			assertThrows(IllegalArgumentException.class, () -> d.createSqlFactoryRegistry().createSqlRequired(p, SqlType.GRANT));
		}
	}

	@Test
	void resolvesLegacyPackageGrantEncodingOnlyAgainstUniqueNativeIdentities() throws Exception {
		var reader=new MariadbRoutinePrivilegeReader(dialect(11,8,0));
		String schema="schema日本語", name="package日本語";
		String legacySchema=new String(schema.getBytes(java.nio.charset.StandardCharsets.UTF_8),java.nio.charset.Charset.forName("windows-1252"));
		String legacyName=new String(name.getBytes(java.nio.charset.StandardCharsets.UTF_8),java.nio.charset.Charset.forName("windows-1252"));
		var grant=reader.createPrivileges(row("PACKAGE","reader","%","N","Execute")).getFirst();
		grant.setSchemaName(legacySchema);grant.setObjectName(legacyName);
		var ids=new java.util.ArrayList<String[]>();ids.add(new String[]{schema,name,"PACKAGE",legacySchema,legacyName});
		reader.resolvePackageGrants(identityConnection(ids),List.of(grant));
		assertEquals(schema,grant.getSchemaName());assertEquals(name,grant.getObjectName());
		assertEquals(legacyName,grant.getSpecifics().get("mariadb_raw_grant_name"));
		assertTrue(dialect(11,8,0).createSqlFactoryRegistry().createSqlRequired(grant,SqlType.GRANT).getFirst().getSqlText().contains(name));
		var orphan=grant.clone().setObjectName("missing");reader.resolvePackageGrants(identityConnection(ids),List.of(orphan));
		assertThrows(IllegalArgumentException.class,()->dialect(11,8,0).createSqlFactoryRegistry().createSqlRequired(orphan,SqlType.GRANT));
		ids.add(new String[]{legacySchema,legacyName,"PACKAGE","other","other"});
		var ambiguous=grant.clone().setSchemaName(legacySchema).setObjectName(legacyName);
		assertThrows(IllegalArgumentException.class,()->reader.resolvePackageGrants(identityConnection(ids),List.of(ambiguous)));
		assertThrows(IllegalArgumentException.class,()->new MariadbRoutinePrivilegeReader(dialect(10,3,4)).createPrivileges(row("PACKAGE","r","%","N","Execute")));
	}

	private static Connection identityConnection(List<String[]> rows) {
		int[] offset={-1};
		var loader=Connection.class.getClassLoader();
		var result=(java.sql.ResultSet)java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{java.sql.ResultSet.class},(p,m,a)->switch(m.getName()) {
			case "next"->++offset[0]<rows.size();case "getString"->rows.get(offset[0])[(int)a[0]-1];case "close"->null;default->throw new UnsupportedOperationException(m.getName());
		});
		var statement=(java.sql.Statement)java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{java.sql.Statement.class},(p,m,a)->switch(m.getName()) {
			case "executeQuery"->result;case "close"->null;default->throw new UnsupportedOperationException(m.getName());
		});
		return (Connection)java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{Connection.class},(p,m,a)->switch(m.getName()) {
			case "createStatement"->statement;default->throw new UnsupportedOperationException(m.getName());
		});
	}

	@Test
	void queriesOnceAndIsolatesThePreRoleVersionBoundary() {
		final int[] queries = { 0 };
		final var reader = new MariadbRoutinePrivilegeReader(dialect(10, 0, 5)) {
			@Override
			protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext context,
					final ResultSetNextHandler handler) {
				queries[0]++;
				final String sql = node.eval(context).getSql();
				assertTrue(sql.contains("mysql.procs_priv"));
				assertEquals(queries[0] == 2, sql.contains("mysql.user"));
				assertFalse(sql.contains("SELECT *"));
				assertFalse(sql.contains("Password"));
				assertFalse(sql.contains("authentication_string"));
				try {
					for (int i = 0; i < 50; i++)
						handler.handleResultSetNext(row("FUNCTION", "reader" + i, "%", "N", "Execute"));
				} catch (final SQLException e) {
					throw new IllegalStateException(e);
				}
				return null;
			}
		};
		for (final int patch : List.of(4, 5)) {
			final var version = new ProductVersionInfo().setMajorVersion(10).setMinorVersion(0).setRevision(patch);
			final var context = new ParametersContext();
			context.put("objectName", "same`name");
			assertEquals(50, reader.doGetAll(null, context, version).size());
		}
		assertEquals(2, queries[0]);
		final var denied = new MariadbRoutinePrivilegeReader(dialect(11, 8, 0)) {
			@Override
			protected JdbcQueryHandler execute(final Connection c, final SqlNode n, final ParametersContext p,
					final ResultSetNextHandler h) {
				throw new IllegalStateException("permission denied");
			}
		};
		assertThrows(IllegalStateException.class,
				() -> denied.doGetAll(null, new ParametersContext(), new ProductVersionInfo().setMajorVersion(11).setMinorVersion(8)));
	}
}
