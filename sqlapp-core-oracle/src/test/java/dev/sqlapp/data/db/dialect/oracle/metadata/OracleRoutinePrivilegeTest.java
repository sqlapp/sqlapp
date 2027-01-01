package dev.sqlapp.data.db.dialect.oracle.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class OracleRoutinePrivilegeTest {
	@Test
	void enabledFrom10gThroughNewestCatalog() {
		var resolver = DialectResolver.getInstance();
		assertNull(DialectHolder.defaultDialect.getCatalogReader().getRoutinePrivilegeReader());
		for (int major : List.of(10, 11, 12, 18, 19, 21, 23, 26))
			assertInstanceOf(OracleRoutinePrivilegeReader.class,
					resolver.getDialect("Oracle", major, 0, null).getCatalogReader().getRoutinePrivilegeReader());
	}

	@Test
	void readsAllGrantsInOneQueryAndReplaysAfterXml() throws Exception {
		for (boolean dba : List.of(true, false))
			readsAndReplays(dba);
	}

	private void readsAndReplays(boolean dba) throws Exception {
		AtomicInteger calls = new AtomicInteger();
		var reader = new OracleRoutinePrivilegeReader(DialectHolder.oracle10gDialect) {
			@Override
			protected boolean isDba(Connection connection) {
				return dba;
			}

			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				calls.incrementAndGet();
				assertEquals(dba, n.toString().contains("DBA_TAB_PRIVS"));
				try {
					for (String schema : List.of("Other Schema", "別スキーマ"))
						for (String action : List.of("EXECUTE", "DEBUG")) {
							var values = Map.of("TABLE_SCHEMA", schema, "TABLE_NAME", "pkg\"name", "GRANTOR", "OWNER",
									"GRANTEE", "PUBLIC", "PRIVILEGE_TYPE", action, "GRANTABLE", "YES");
							h.handleResultSetNext(new ExResultSet(null) {
								@Override
								public String getString(String name) {
									return values.get(name.toUpperCase(java.util.Locale.ROOT));
								}
							});
						}
				} catch (SQLException e) {
					throw new RuntimeException(e);
				}
				return null;
			}
		};
		var grants = reader.doGetAll(null, new ParametersContext(), new ProductVersionInfo());
		assertEquals(1, calls.get());
		assertEquals(4, grants.size());
		var registry = DialectHolder.oracle10gDialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		for (var original : grants) {
			RoutinePrivilege p = SchemaUtils.readXml(new java.io.StringReader(original.asXml()));
			assertEquals(original, p);
			assertEquals("OWNER", p.getGrantorName());
			assertNull(p.getSpecificName());
			assertEquals("GRANT " + p.getPrivilege() + " ON \"" + p.getSchemaName()
					+ "\".\"pkg\"\"name\" TO PUBLIC WITH GRANT OPTION",
					registry.createSql(p, SqlType.GRANT).getFirst().getSqlText());
			assertEquals("REVOKE " + p.getPrivilege() + " ON \"" + p.getSchemaName()
					+ "\".\"pkg\"\"name\" FROM PUBLIC", registry.createSql(p, SqlType.REVOKE).getFirst().getSqlText());
		}
	}

	private RoutinePrivilege privilege() {
		return new RoutinePrivilege().setObjectName("f").setGranteeName("user\"name");
	}

	@Test
	void quotesGranteeAndValidatesUnsupportedRequests() {
		var registry = DialectHolder.oracle26aiDialect.createSqlFactoryRegistry();
		assertEquals("GRANT EXECUTE ON \"f\" TO \"user\"\"name\"",
				registry.createSql(privilege(), SqlType.GRANT).getFirst().getSqlText());
		for (var invalid : List.of(privilege().setPrivilege("DELETE"), privilege().setGranteeName(null),
				privilege().setObjectName(" "), privilege().setSpecificName("f(number)"),
				privilege().setState(PrivilegeState.Deny)))
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(invalid, SqlType.GRANT));
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(privilege().setState(PrivilegeState.Grant), SqlType.REVOKE));
	}
}
