/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Catalog fixtures; no external database is used. */
class ClickHouseMetadataTest {
	@Test
	void mapsModernAccessObjectTargetsAndNullWildcardsWithOneCatalogQuery() throws Exception {
		Fixture fixture = new Fixture();
		for (String target : new String[] { "quoted* name", "", null }) {
			var row = new HashMap<String, Object>();
			row.put("grantee", "reader"); row.put("database", null); row.put("table", null);
			row.put("access_type", "NAMED COLLECTION"); row.put("access_object", target);
			row.put("grant_option", "1"); row.put("is_partial_revoke", "0"); row.put("is_wildcard", "0");
			fixture.rows.add(row);
		}
		var reader = new ClickHouseObjectPrivilegeReader(DialectHolder.defaultDialect) {
			@Override protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var privileges = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals("quoted* name", privileges.getFirst().getObjectName());
		assertNull(privileges.getLast().getObjectName());
		for (var privilege : privileges) {
			ObjectPrivilege restored = SchemaUtils.readXml(new StringReader(privilege.asXml()));
			assertEquals(privilege, restored);
			assertTrue(DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getFirst().getSqlText().contains(" ON "));
		}
	}

	@Test
	void parsesAccessObjectGrantsWithoutLosingTargetsOrRevocations() throws Exception {
		var grants = ClickHouseGrantScopes.accessObjects("GRANT CREATE NAMED COLLECTION, DROP NAMED COLLECTION ON `quoted* name` TO `quoted reader` WITH GRANT OPTION");
		assertEquals(2, grants.size());
		assertEquals("quoted* name", grants.getFirst().getObjectName());
		assertTrue(grants.getFirst().isGrantable());
		assertEquals("quoted reader", grants.getFirst().getGranteeName());
		ObjectPrivilege restored = SchemaUtils.readXml(new StringReader(grants.getFirst().asXml()));
		assertEquals(grants.getFirst(), restored);
		var revoke = ClickHouseGrantScopes.accessObjects("REVOKE GRANT OPTION FOR TABLE ENGINE ON * FROM reader").getFirst();
		assertEquals(PrivilegeState.Revoke, revoke.getState());
		assertTrue(revoke.isGrantable());
		assertNull(revoke.getObjectName());
		assertEquals("1", revoke.getSpecifics().get("clickhouse.table_wildcard"));
		assertTrue(ClickHouseGrantScopes.accessObjects("GRANT SELECT ON db.table TO reader").isEmpty());
		assertThrows(IllegalArgumentException.class, () -> ClickHouseGrantScopes.accessObjects("GRANT TABLE ENGINE ON db.table TO reader"));
	}

	@Test
	void readsSkippingIndexesAndUnpopulatedProjectionsInBatches() {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("index_name", "ix", "table_schema", "db", "table_name", "t", "type_full",
				"bloom_filter(0.01)", "expr", "payload", "granularity", "3",
				"data_length", 4096L));
		var indexReader = new ClickHouseIndexReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var indexes = indexReader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertFalse(indexes.getFirst().isUnique());
		assertEquals(4096L, indexes.getFirst().getStatistics().getDataBytes());
		assertFalse(ClickHouseIndexReader.hasSize(null));
		assertFalse(ClickHouseIndexReader.hasSize(new ProductVersionInfo().setMajorVersion(21).setMinorVersion(8)));
		assertTrue(ClickHouseIndexReader.hasSize(new ProductVersionInfo().setMajorVersion(21).setMinorVersion(11)));
		assertTrue(ClickHouseIndexReader.hasSize(new ProductVersionInfo().setMajorVersion(24).setMinorVersion(3)));
		assertEquals("bloom_filter(0.01)", indexes.getFirst().getSpecifics().get("clickhouse.type"));
		fixture.rows.clear();
		fixture.queries.clear();
		for (String table : List.of("t1", "t2")) {
			var row = tableRow(table);
			row.put("create_table_query", "CREATE TABLE db." + table
					+ " (id UInt64, PROJECTION p (SELECT id ORDER BY id)) ENGINE = MergeTree ORDER BY id");
			fixture.rows.add(row);
		}
		var projectionReader = new ClickHouseProjectionReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var projections = projectionReader.doGetAll(null, new ParametersContext(), null);
		assertEquals(List.of("t1/p", "t2/p"), projections.stream().map(Projection::getName).toList());
		assertEquals(1, fixture.queries.size());
		assertEquals("p", projections.getFirst().getSpecifics().get("clickhouse.name"));
	}

	@Test
	void tablesAreReadInOneQueryAndKeepExecutableDefinition() throws Exception {
		Fixture fixture = new Fixture();
		for (int i = 0; i < 100; i++)
			fixture.rows.add(tableRow("t" + i));
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var tables = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(100, tables.size());
		assertEquals(1, fixture.queries.size());
		assertTrue(fixture.queries.getFirst().contains("system.tables"));
		assertFalse(fixture.queries.getFirst().contains("SHOW CREATE"));
		var table = tables.getFirst();
		assertTrue(table.getConstraints().isEmpty(), "MergeTree primary key must not be reported as unique");
		assertEquals("id", table.getSpecifics().get("clickhouse.primary_key"));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals("CREATE TABLE db.t0 (id UInt64) ENGINE = MergeTree ORDER BY id", DialectHolder.defaultDialect
				.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void columnsKeepOrderTypesAndGenerationKindsWithOneQuery() {
		Fixture fixture = new Fixture();
		fixture.rows.add(columnRow("id", "UInt64", "", ""));
		fixture.rows.add(columnRow("text", "LowCardinality(Nullable(String))", "DEFAULT", "'a'"));
		fixture.rows.add(columnRow("derived", "UInt64", "MATERIALIZED", "id * 2"));
		fixture.rows.add(columnRow("alias", "UInt64", "ALIAS", "id + 1"));
		fixture.rows.add(columnRow("tuple", "Tuple(MixedCase UInt64, `with  spaces` String)", "", ""));
		var reader = new ClickHouseColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var columns = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals(List.of("id", "text", "derived", "alias", "tuple"),
				columns.stream().map(Column::getName).toList());
		assertTrue(fixture.queries.getFirst().contains("default_kind != 'EPHEMERAL'"));
		assertTrue(columns.get(0).isNotNull());
		assertFalse(columns.get(1).isNotNull());
		assertEquals("'a'", columns.get(1).getDefaultValue());
		assertEquals("id * 2", columns.get(2).getFormula());
		assertNull(columns.get(2).getDefaultValue());
		assertEquals("ALIAS", columns.get(3).getSpecifics().get("clickhouse.default_kind"));
		columns.get(4).setDataTypeName(columns.get(4).getDataTypeName());
		assertEquals("Tuple(MixedCase UInt64, `with  spaces` String)", columns.get(4).getDataTypeName());
	}

	@Test
	void missingDdlAndUnknownDefaultKindsFail() {
		Fixture fixture = new Fixture();
		var row = tableRow("broken");
		row.put("create_table_query", "");
		fixture.rows.add(row);
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		assertThrows(RuntimeException.class, () -> reader.doGetAll(null, new ParametersContext(), null));
		fixture.rows.clear();
		fixture.rows.add(columnRow("c", "Int8", "UNRECOGNIZED", "x"));
		var columns = new ClickHouseColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		assertThrows(RuntimeException.class, () -> columns.doGetAll(null, new ParametersContext(), null));
	}

	@Test
	void filtersAreBoundAndKeepCase() {
		Fixture fixture = new Fixture();
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		ParametersContext context = new ParametersContext();
		context.put("schemaName", List.of("MixedDb"));
		context.put("tableName", List.of("a'quoted"));
		reader.doGetAll(null, context, null);
		String sql = fixture.queries.getFirst();
		assertTrue(sql.contains("database IN"), sql);
		assertTrue(sql.contains("name IN"), sql);
		assertFalse(sql.contains("a'quoted"), sql);
	}

	@Test
	void readerTreeUsesSchemaModelAndDisablesRelationalMetadata() {
		var catalog = DialectHolder.defaultDialect.getCatalogReader();
		var schema = catalog.getSchemaReader();
		assertInstanceOf(ClickHouseSchemaReader.class, schema);
		assertInstanceOf(ClickHouseMaterializedViewReader.class, schema.getMaterializedViewReader());
		assertNull(schema.getSequenceReader());
		assertNull(schema.getTableReader().getUniqueConstraintReader());
		assertNull(schema.getTableReader().getForeignKeyConstraintReader());
	}

	@Test
	void readsServerSettingsInOneQueryWithoutInventingDefaults() throws Exception {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("name", "max_connections", "value", "4096", "description", "connections",
				"type", "UInt64", "changed", "1"));
		var reader = new ClickHouseSettingReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		ParametersContext context = new ParametersContext();
		context.put("settingName", List.of("max_connections"));
		var settings = reader.doGetAll(null, context, null);
		assertEquals(1, fixture.queries.size());
		assertTrue(fixture.queries.getFirst().contains("system.server_settings"));
		assertTrue(fixture.queries.getFirst().contains("name IN"));
		Setting setting = settings.getFirst();
		assertEquals("4096", setting.getValue());
		assertNull(setting.getDefaultValue());
		assertEquals("1", setting.getSpecifics().get("clickhouse.changed"));
		Setting restored = SchemaUtils.readXml(new StringReader(setting.asXml()));
		assertEquals(setting, restored);
		assertInstanceOf(ClickHouseSettingReader.class, DialectHolder.defaultDialect.getCatalogReader().getSettingReader());
	}

	@Test
	void readsUsersAndMembershipWithoutAuthenticationSecrets() throws Exception {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("name", "reader", "id", "uuid", "storage", "local_directory",
				"default_database", "quoted database"));
		var users = new ClickHouseUserReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var user = users.doGetAll(null, new ParametersContext(), null).getFirst();
		assertEquals("reader", user.getName());
		assertEquals("uuid", user.getId());
		assertEquals("quoted database", user.getDefaultSchemaName());
		assertEquals(1, fixture.queries.size());
		assertFalse(fixture.queries.getFirst().contains("auth"));
		fixture.rows.set(0, Map.of("name", "reader ", "id", "uuid", "storage", "local_directory"));
		assertThrows(IllegalArgumentException.class, () -> users.doGetAll(null, new ParametersContext(), null));
		fixture.rows.clear();
		fixture.rows.add(Map.of("grantee", "reader", "grantee_type", "USER", "granted_role_name", "role",
				"with_admin_option", "1", "granted_role_is_default", "0"));
		var members = new ClickHouseRoleMemberReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var member = members.doGetAll(null, new ParametersContext(), null).getFirst();
		assertTrue(member.isAdmin());
		assertFalse(member.isDefault());
		assertEquals("reader", member.getGranteeName());
		assertEquals("role", member.getMemberRoleName());
		assertEquals(3, fixture.queries.size());
		RoleMember restored = SchemaUtils.readXml(new StringReader(member.asXml()));
		assertEquals(member, restored);
	}

	@Test
	void parsesCanonicalRoleIdentitiesAndRejectsMalformedDefinitions() {
		assertEquals("reader", ClickHouseAccessDefinitions.roleName("CREATE ROLE reader SETTINGS max_threads = 2"));
		assertEquals("a` b", ClickHouseAccessDefinitions.roleName("CREATE ROLE `a`` b` SETTINGS max_threads = 2"));
		assertEquals("a`b", ClickHouseAccessDefinitions.roleName("CREATE ROLE `a\\`b`"));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseAccessDefinitions.roleName("CREATE ROLE "));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseAccessDefinitions.roleName("CREATE USER reader"));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseAccessDefinitions.roleName("CREATE ROLE `broken"));
	}

	@Test
	void distinguishesPrefixGrantsFromQuotedAsterisksAndRoleMembership() {
		assertEquals(new ClickHouseGrantScopes.Scope("reader", "db", "prefix"),
				ClickHouseGrantScopes.prefix("GRANT SELECT ON db.prefix* TO reader"));
		assertEquals(new ClickHouseGrantScopes.Scope("quoted reader", "db prefix", null),
				ClickHouseGrantScopes.prefix("REVOKE SELECT ON `db prefix`*.* FROM `quoted reader`"));
		assertNull(ClickHouseGrantScopes.prefix("GRANT SELECT ON db.* TO reader WITH GRANT OPTION"));
		assertNull(ClickHouseGrantScopes.prefix("GRANT SELECT ON db.`prefix*` TO reader"));
		assertNull(ClickHouseGrantScopes.prefix("GRANT `role ON TO *` TO reader"));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseGrantScopes.prefix("GRANT SELECT ON `broken"));
	}

	@Test
	void readsPrivilegeStatesWithOneQueryAndKeepsNewerScopeMetadata() throws Exception {
		Fixture fixture = new Fixture();
		var row = new HashMap<String, Object>();
		row.put("grantee", "reader");
		row.put("database", "db");
		row.put("table", null);
		row.put("access_type", "SELECT");
		row.put("access_object", "");
		row.put("grant_option", "1");
		row.put("is_partial_revoke", "0");
		row.put("is_wildcard", "1");
		fixture.rows.add(row);
		var reader = new ClickHouseObjectPrivilegeReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var privilege = reader.doGetAll(null, new ParametersContext(), null).getFirst();
		assertEquals(1, fixture.queries.size());
		assertEquals(PrivilegeState.Grant, privilege.getState());
		assertTrue(privilege.isGrantable());
		assertFalse(privilege.isHierarchy());
		assertEquals("1", privilege.getSpecifics().get("clickhouse.table_wildcard"));
		ObjectPrivilege restored = SchemaUtils.readXml(new StringReader(privilege.asXml()));
		assertEquals(privilege, restored);
		assertThrows(UnsupportedOperationException.class,
				() -> DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE));
	}

	private static Map<String, Object> tableRow(String name) {
		return new HashMap<>(Map.of("table_name", name, "table_schema", "db", "remarks", "table comment",
				"create_table_query", "CREATE TABLE db." + name + " (id UInt64) ENGINE = MergeTree ORDER BY id;",
				"engine", "MergeTree", "engine_full", "MergeTree ORDER BY id", "partition_key", "", "sorting_key", "id",
				"primary_key", "id", "sampling_key", ""));
	}

	private static Map<String, Object> columnRow(String name, String type, String kind, String expression) {
		return Map.of("column_name", name, "table_schema", "db", "table_name", "t", "data_type", type, "default_kind",
				kind, "default_expression", expression, "remarks", "column comment", "compression_codec", "");
	}

	private static final class Fixture {
		final List<Map<String, Object>> rows = new ArrayList<>();
		final List<String> queries = new ArrayList<>();

		JdbcQueryHandler execute(SqlNode node, ParametersContext parameters, ResultSetNextHandler handler) {
			queries.add(node.eval(parameters).getSql());
			try {
				for (var row : rows) {
					ResultSet nativeResult = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
							new Class<?>[] { ResultSet.class }, (p, m, a) -> {
								if (m.getName().equals("getString") || m.getName().equals("getObject"))
									return row.get(a[0]);
								if (m.getName().equals("getLong"))
									return row.get(a[0]);
								if (m.getName().equals("wasNull"))
									return false;
								throw new AssertionError(m.getName());
							});
					ExResultSet rs = new ExResultSet(nativeResult) {
						@Override
						public boolean contains(String label) {
							return row.containsKey(label);
						}
					};
					handler.handleResultSetNext(rs);
				}
			} catch (SQLException e) {
				throw new RuntimeException(e);
			}
			return null;
		}
	}
}
