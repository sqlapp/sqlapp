/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerPermissions;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerRoles;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Permission changes and destructive replay fixtures use owned disposable servers only. */
class SqlServerPermissionsDockerTest {
	private static final String SCHEMA = "sales].schema";
	private static final String TABLE = "t].表";
	private static final String VIEW = "v].表";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String target(String name) { return q(SCHEMA) + "." + q(name); }
	private static ObjectPrivilege object(String name, String grantee) {
		return new ObjectPrivilege().setSchemaName(SCHEMA).setObjectName(name).setGranteeName(grantee).setPrivilege("SELECT");
	}
	private static ColumnPrivilege column(String grantee, String name, PrivilegeState state) {
		return new ColumnPrivilege().setSchemaName(SCHEMA).setObjectName(TABLE).setGranteeName(grantee)
				.setColumnName(name).setPrivilege("SELECT").setState(state);
	}
	private static void createObjects(Connection connection) throws SQLException {
		try (var s = connection.createStatement()) {
			s.execute("CREATE TABLE " + target(TABLE) + " (" + q("read]列") + " int, " + q("secret列") + " int)");
			s.execute("CREATE VIEW " + target(VIEW) + " AS SELECT * FROM " + target(TABLE));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest", "2025-latest-cs"})
	void replaysPermissionStatesAndGrantorsWithoutLosingColumnExceptions(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version.replace("-cs", ""))
				.acceptLicense().withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var connection = db.createConnection(""); var s = connection.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_PERMISSIONS" + (version.endsWith("-cs") ? " COLLATE Latin1_General_100_CS_AS" : ""));
				s.execute("USE SQLAPP_PERMISSIONS"); s.execute("CREATE SCHEMA " + q(SCHEMA)); s.execute("CREATE SCHEMA other");
				createObjects(connection);
				s.execute("CREATE TABLE other." + q(TABLE) + " (id int)");
				s.execute("CREATE PROCEDURE dbo.not_a_table AS SELECT 1");
				for (String user : List.of("role_user","except_user","deny_user","deny_column","col_wg","grantor]名","downstream","limited","from_limited","tx_user"))
					s.execute("CREATE USER " + q(user) + " WITHOUT LOGIN");
				SqlServerRoles.create(connection,"role]名"); SqlServerRoles.addMember(connection,"role]名","role_user");
				System.out.println("SQL Server permissions: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion() + "; " + version);
				SqlServerPermissions.apply(connection,object(TABLE,"role]名"));
				SqlServerPermissions.apply(connection,object(TABLE,"except_user"));
				SqlServerPermissions.apply(connection,column("except_user","secret列",PrivilegeState.Revoke));
				SqlServerPermissions.apply(connection,object(TABLE,"deny_user").setState(PrivilegeState.Deny));
				SqlServerPermissions.apply(connection,column("deny_user","read]列",PrivilegeState.Grant));
				SqlServerPermissions.apply(connection,object(TABLE,"deny_column"));
				SqlServerPermissions.apply(connection,column("deny_column","secret列",PrivilegeState.Deny));
				SqlServerPermissions.apply(connection,column("col_wg","read]列",PrivilegeState.Grant).setGrantable(true));
				final var grantOption = object(VIEW,"grantor]名").setGrantable(true);
				SqlServerPermissions.apply(connection,grantOption);
				SqlServerPermissions.apply(connection,object(VIEW,"downstream").setGrantorName("grantor]名"));
				assertThrows(SQLException.class,()->SqlServerPermissions.revoke(connection,grantOption));
				verifyAccess(connection);
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var objects = dialect.getCatalogReader().getObjectPrivilegeReader(); objects.setSchemaName(SCHEMA);
				final var columns = dialect.getCatalogReader().getColumnPrivilegeReader(); columns.setSchemaName(SCHEMA);
				s.execute("GRANT SELECT ON OBJECT::other." + q(TABLE) + " TO role_user");
				final var queries = new ArrayList<String>();
				final var objectRows = objects.getAll(counting(connection,queries));
				assertEquals(1,queries.size(),queries.toString()); queries.clear();
				final var columnRows = columns.getAll(counting(connection,queries)); assertEquals(1,queries.size());
				assertTrue(objectRows.stream().noneMatch(p->"col_wg".equals(p.getGranteeName())));
				assertTrue(objectRows.stream().allMatch(p->SCHEMA.equals(p.getSchemaName())));
				assertTrue(columnRows.stream().anyMatch(p->"except_user".equals(p.getGranteeName()) && p.getState()==PrivilegeState.Revoke));
				assertTrue(columnRows.stream().anyMatch(p->"col_wg".equals(p.getGranteeName()) && p.isGrantable()));
				assertTrue(objectRows.stream().anyMatch(p->"downstream".equals(p.getGranteeName()) && "grantor]名".equals(p.getGrantorName())));
				objects.setObjectName(TABLE); assertTrue(objects.getAll(connection).stream().allMatch(p->TABLE.equals(p.getObjectName())));
				objects.setObjectName(TABLE + "' OR 1=1 --"); assertTrue(objects.getAll(connection).isEmpty()); objects.setObjectName(null);
				columns.setTableName("missing"); assertTrue(columns.getAll(connection).isEmpty());
				columns.setTableName(TABLE); columns.setColumnName("secret列");
				assertTrue(columns.getAll(connection).stream().allMatch(p->"secret列".equals(p.getColumnName())));
				columns.setTableName(null); columns.setColumnName(null);
				final var wrongDb = object(TABLE,"tx_user").setCatalogName("master");
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(connection,wrongDb));
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(connection,new ObjectPrivilege().setSchemaName("dbo").setObjectName("not_a_table").setGranteeName("tx_user").setPrivilege("SELECT")));
				connection.setAutoCommit(false); SqlServerPermissions.apply(connection,object(TABLE,"tx_user")); connection.rollback();
				assertTrue(objects.getAll(connection).stream().noneMatch(p->"tx_user".equals(p.getGranteeName())));
				connection.rollback(); connection.setAutoCommit(true);
				connection.setAutoCommit(false); SqlServerPermissions.revoke(connection,object(TABLE,"role]名")); connection.rollback();
				assertTrue(objects.getAll(connection).stream().anyMatch(p->"role]名".equals(p.getGranteeName())));
				connection.rollback(); connection.setAutoCommit(true);
				s.execute("EXECUTE AS USER='limited'");
				try { assertThrows(SQLException.class,()->SqlServerPermissions.apply(connection,object(TABLE,"from_limited"))); }
				finally { s.execute("REVERT"); }
				SqlServerPermissions.apply(connection,object(TABLE,"limited").setGrantable(true));
				s.execute("EXECUTE AS USER='limited'");
				try {
					SqlServerPermissions.apply(connection,object(TABLE,"from_limited"));
					assertTrue(objects.getAll(connection).stream().anyMatch(p->"limited".equals(p.getGranteeName())));
				} finally { s.execute("REVERT"); }
				final Catalog snapshot = new Catalog("SQLAPP_PERMISSIONS");
				for (var p : objects.getAll(connection)) snapshot.getObjectPrivileges().add(p);
				for (var p : columns.getAll(connection)) snapshot.getColumnPrivileges().add(p);
				final Catalog replay = SchemaUtils.readXml(new StringReader(snapshot.asXml()));
				s.execute("DROP VIEW " + target(VIEW)); s.execute("DROP TABLE " + target(TABLE)); createObjects(connection);
				final var ordered = new ArrayList<>(replay.getObjectPrivileges());
				ordered.sort(Comparator.comparingInt(p->"dbo".equals(p.getGrantorName())?0:1));
				for (var p : ordered) SqlServerPermissions.apply(connection,p);
				for (var p : replay.getColumnPrivileges()) SqlServerPermissions.apply(connection,p);
				verifyAccess(connection);
				assertEquals(snapshot.getObjectPrivileges().size(),objects.getAll(connection).size());
				assertEquals(snapshot.getColumnPrivileges().size(),columns.getAll(connection).size());
				final var cascade = object(VIEW,"grantor]名").setGrantorName("dbo"); cascade.getSpecifics().put("CASCADE","true");
				SqlServerPermissions.revoke(connection,cascade);
				assertTrue(objects.getAll(connection).stream().noneMatch(p->VIEW.equals(p.getObjectName())));
				assertTrue(connection.getAutoCommit()); assertEquals("SQLAPP_PERMISSIONS",connection.getCatalog());
			}
		}
	}

	private static void verifyAccess(Connection connection) throws SQLException {
		canSelect(connection,"role_user","read]列",true); canSelect(connection,"role_user","secret列",true);
		canSelect(connection,"except_user","read]列",true); canSelect(connection,"except_user","secret列",false);
		canSelect(connection,"deny_user","read]列",true); canSelect(connection,"deny_user","secret列",false);
		canSelect(connection,"deny_column","read]列",true); canSelect(connection,"deny_column","secret列",false);
		canSelect(connection,"col_wg","read]列",true); canSelect(connection,"col_wg","secret列",false);
	}
	private static void canSelect(Connection connection,String user,String column,boolean allowed) throws SQLException {
		try (var s = connection.createStatement()) {
			s.execute("EXECUTE AS USER=N'" + user.replace("'","''") + "'");
			try {
				if (allowed) { try (var rows = s.executeQuery("SELECT " + q(column) + " FROM " + target(TABLE))) { assertFalse(rows.next()); } }
				else assertThrows(SQLException.class,()->s.executeQuery("SELECT " + q(column) + " FROM " + target(TABLE)));
			} finally { s.execute("REVERT"); }
		}
	}
	private static Connection counting(Connection connection,List<String> queries) {
		return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
			if (method.getName().equals("prepareStatement") && args[0] instanceof String sql && sql.contains("FROM sys.database_permissions perm")) queries.add(sql);
			try { return method.invoke(connection,args); } catch (InvocationTargetException e) { throw e.getCause(); }
		});
	}
}
