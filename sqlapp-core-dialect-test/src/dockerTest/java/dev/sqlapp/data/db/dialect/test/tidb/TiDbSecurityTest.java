/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantRoleMemberFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class TiDbSecurityTest {
	@Test
	void restoresQuotedRolesMembershipAndPrivilegesWithHostQualifiedAccounts() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_security_");
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String user = "user`" + suffix;
		String role = MySqlAccount.name("role`" + suffix, "%");
		String account = MySqlAccount.name(user, "%");
		String secondAccount = MySqlAccount.name(user, "localhost");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			var registry = dialect.createSqlFactoryRegistry();
			try {
				// Credentials are provisioned separately. This test never creates an unlocked account.
				statement.execute("CREATE USER " + MySqlAccount.sql(account) + " ACCOUNT LOCK");
				statement.execute("CREATE USER " + MySqlAccount.sql(secondAccount) + " ACCOUNT LOCK");
				statement.execute("CREATE TABLE `order lines` (`line` BIGINT, protected_value BIGINT)");
				for (var operation : registry.createSql(new Role(role), SqlType.CREATE)) statement.execute(operation.getSqlText());
				var membership = new RoleMember().setMemberRoleName(role).setGranteeName(account).setDefault(true);
				var factory = (MySqlGrantRoleMemberFactory) registry.getSqlFactory(membership, SqlType.GRANT);
				for (var operation : factory.createRestoreSql(List.of(membership))) statement.execute(operation.getSqlText());
				var tablePrivilege = new ObjectPrivilege().setSchemaName(database).setObjectName("order lines")
						.setGranteeName(role).setPrivilege("SELECT").setGrantable(true);
				for (var operation : registry.createSql(tablePrivilege, SqlType.GRANT)) statement.execute(operation.getSqlText());
				var columnPrivilege = new ColumnPrivilege().setSchemaName(database).setObjectName("order lines")
						.setColumnName("line").setGranteeName(account).setPrivilege("UPDATE");
				boolean columnPrivilegesSupported = dialect instanceof dev.sqlapp.data.db.dialect.tidb.TiDb856;
				if (columnPrivilegesSupported) {
					for (var operation : registry.createSql(columnPrivilege, SqlType.GRANT)) statement.execute(operation.getSqlText());
				} else assertThrows(UnsupportedOperationException.class, () -> registry.createSql(columnPrivilege, SqlType.GRANT));
				var globalPrivilege = new UserPrivilege().setGranteeName(account).setPrivilege("PROCESS");
				for (var operation : registry.createSql(globalPrivilege, SqlType.GRANT)) statement.execute(operation.getSqlText());
				var dynamicPrivilege = new UserPrivilege().setGranteeName(account).setPrivilege("ROLE_ADMIN").setGrantable(true);
				for (var operation : registry.createSql(dynamicPrivilege, SqlType.GRANT)) statement.execute(operation.getSqlText());
				var reader = dialect.getCatalogReader();
				assertTrue(reader.getUserReader().getAllFull(connection).stream().anyMatch(u -> account.equals(u.getName())));
				assertTrue(reader.getUserReader().getAllFull(connection).stream().anyMatch(u -> secondAccount.equals(u.getName())));
				assertTrue(reader.getRoleReader().getAllFull(connection).stream().anyMatch(r -> role.equals(r.getName())));
				var restored = reader.getRoleMemberReader().getAllFull(connection).stream()
						.filter(m -> account.equals(m.getGranteeName()) && role.equals(m.getMemberRoleName())).findFirst().orElseThrow();
				assertFalse(restored.isAdmin());
				assertTrue(restored.isDefault());
				var tablePrivileges = reader.getObjectPrivilegeReader().getAllFull(connection);
				var readTable = tablePrivileges.stream()
						.filter(p -> role.equals(p.getGranteeName()) && "SELECT".equalsIgnoreCase(p.getPrivilege())).findFirst()
						.orElseThrow(() -> new AssertionError(tablePrivileges.toString()));
				assertTrue(readTable.isGrantable());
				Object readColumn = null;
				if (columnPrivilegesSupported) {
					readColumn = reader.getColumnPrivilegeReader().getAllFull(connection).stream()
							.filter(p -> account.equals(p.getGranteeName()) && "UPDATE".equalsIgnoreCase(p.getPrivilege())).findFirst().orElseThrow();
				} else assertNull(reader.getColumnPrivilegeReader());
				var readGlobal = reader.getUserPrivilegeReader().getAllFull(connection).stream()
						.filter(p -> account.equals(p.getGranteeName()) && "PROCESS".equalsIgnoreCase(p.getPrivilege())).findFirst().orElseThrow();
				var readDynamic = reader.getUserPrivilegeReader().getAllFull(connection).stream()
						.filter(p -> account.equals(p.getGranteeName()) && "ROLE_ADMIN".equals(p.getPrivilege())).findFirst().orElseThrow();
				assertTrue(readDynamic.isGrantable());
				var captured = new java.util.ArrayList<String>();
				var queryCount = new java.util.concurrent.atomic.AtomicInteger();
				var counted = dev.sqlapp.data.db.dialect.test.CountingJdbc.wrap(connection, sql -> {
					captured.add(sql);
					return true;
				}, queryCount);
				var filtered = reader.getUserPrivilegeReader();
				filtered.setUserName(account);
				var accountPrivileges = filtered.getAllFull(counted);
				assertEquals(3, queryCount.get(), captured.toString());
				assertFalse(accountPrivileges.isEmpty());
				assertTrue(accountPrivileges.stream().allMatch(p -> account.equals(p.getGranteeName())));
				assertTrue(captured.stream().noneMatch(sql -> sql.toLowerCase(java.util.Locale.ROOT).contains("authentication_string")
						|| sql.toLowerCase(java.util.Locale.ROOT).contains("password")));
				if (columnPrivilegesSupported) {
					String password = UUID.randomUUID().toString().replace("-", "");
					statement.execute("ALTER USER " + MySqlAccount.sql(account) + " IDENTIFIED BY '" + password + "' ACCOUNT UNLOCK");
					try (var limited = java.sql.DriverManager.getConnection(TiDbTestServer.url(database, null), user, password);
							var limitedStatement = limited.createStatement()) {
						limitedStatement.executeUpdate("UPDATE `order lines` SET `line`=1");
						assertThrows(java.sql.SQLException.class, () -> limitedStatement.executeUpdate("UPDATE `order lines` SET protected_value=1"));
					}
				}
				var privileges = new java.util.ArrayList<Object>(List.of(readTable, readGlobal, readDynamic));
				if (readColumn != null) privileges.add(readColumn);
				for (Object privilege : privileges) {
					for (var operation : registry.createSql(privilege, SqlType.REVOKE)) statement.execute(operation.getSqlText());
					for (var operation : registry.createSql(privilege, SqlType.GRANT)) statement.execute(operation.getSqlText());
				}
				for (var operation : registry.createSql(membership, SqlType.REVOKE)) statement.execute(operation.getSqlText());
				assertTrue(reader.getRoleMemberReader().getAllFull(connection).stream()
						.noneMatch(m -> account.equals(m.getGranteeName()) && role.equals(m.getMemberRoleName())));
			} finally {
				statement.execute("DROP USER IF EXISTS " + MySqlAccount.sql(account) + ", " + MySqlAccount.sql(secondAccount));
				statement.execute("DROP ROLE IF EXISTS " + MySqlAccount.sql(role));
			}
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}
}
