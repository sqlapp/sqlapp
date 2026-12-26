/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.tidb.resolver.TiDbDialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import java.sql.DatabaseMetaData;
import java.lang.reflect.Proxy;
import java.util.Map;

class TiDbSecuritySqlTest {
	private final TiDb75 dialect = new TiDb75();

	@Test
	void resolvesColumnPrivilegePatchBoundaryWithoutLosingDialectOptions() {
		for (String version : java.util.List.of("8.5.5", "8.5.6", "8.5.7", "8.6.0", "7.5.6")) {
			var metadata = (DatabaseMetaData) Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(),
					new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
					case "getDatabaseProductName" -> "MySQL";
					case "getDatabaseProductVersion" -> "8.0.11-TiDB-v" + version;
					default -> throw new AssertionError(method.getName());
				});
			var resolved = new TiDbDialectResolver().resolveDatabaseMetaData(metadata);
			assertEquals(java.util.Set.of("8.5.6", "8.5.7", "8.6.0").contains(version), resolved instanceof TiDb856);
		}
		var resolver = DialectResolver.getInstance();
		assertInstanceOf(TiDb856.class, resolver.getDialect("TiDB", 8, 5, 6));
		assertFalse(resolver.getDialect("TiDB", 8, 5, null) instanceof TiDb856);
		var configured = (TiDb856) resolver.getDialect("TiDB", 8, 5, 6,
				Map.of("mysql.tinyInt1Mapping", "numeric", "tidb.maintenanceClusterId", "test-cluster", "tidb.readExtendedTableOptions", "true"));
		assertEquals(MySqlTinyInt1Mapping.NUMERIC, configured.getTinyInt1Mapping());
		assertEquals("test-cluster", configured.getMaintenanceClusterId());
		assertTrue(configured.isReadExtendedTableOptions());
	}

	@Test
	void requiresExplicitAccountsAndRejectsUnsupportedPrivilegesAndConflictingStates() {
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(new Role("bare_role"), SqlType.CREATE));
		var member = new RoleMember().setMemberRoleName("'role'@'%'").setGranteeName("'user'@'%'").setAdmin(true);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(member, SqlType.GRANT));
		var privilege = new ObjectPrivilege().setSchemaName("schema").setObjectName("table")
				.setGranteeName("'reader'@'%'").setPrivilege("TRIGGER");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.GRANT));
		privilege.setPrivilege("SELECT, UPDATE");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.GRANT));
		privilege.setPrivilege("SELECT").setState(PrivilegeState.Revoke);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.GRANT));
		var global = new UserPrivilege().setGranteeName("'reader'@'%'").setPrivilege("EXECUTE");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(global, SqlType.GRANT));
		global.setPrivilege("UNRECOGNIZED_DYNAMIC_PRIVILEGE");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(global, SqlType.GRANT));
		var column = new ColumnPrivilege().setSchemaName("schema").setObjectName("table")
				.setColumnName("column").setGranteeName("'reader'@'%'").setPrivilege("DELETE");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(column, SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> new TiDb856().createSqlFactoryRegistry().createSql(column, SqlType.GRANT));
	}

	@Test
	void generatesModeIndependentIdentifiersAndBoundedSequenceQueries() {
		var registry = dialect.createSqlFactoryRegistry();
		String roleSql = registry.createSql(new Role("'role''name'@'%'") , SqlType.CREATE).getFirst().getSqlText();
		assertEquals("CREATE ROLE `role'name`@`%`", roleSql);
		assertTrue(dialect.supportsSequencePreallocation());
		assertEquals(1000, dialect.getSequenceQueryBatchSize());
		String sql = registry.createSql(new Sequence("sequence").setSchemaName("schema"), SqlType.SEQUENCE_NEXT_VALUES)
				.getFirst().getSqlText();
		assertTrue(sql.startsWith("WITH RECURSIVE"), sql);
		assertTrue(sql.contains("NEXT VALUE FOR"), sql);
		assertTrue(sql.contains("max_n > 0"), sql);
	}
}
