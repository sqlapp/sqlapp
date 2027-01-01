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
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2005RoutinePrivilegeReader;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerPermissions;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerRoles;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Native routine permission checks use owned disposable databases only. */
class SqlServerRoutinePermissionsDockerTest {
	private static final String SCHEMA="routine].schema";
	private static final String PROC="p].名";
	private static String q(String name) { return "["+name.replace("]","]]")+"]"; }
	private static String target(String name) { return q(SCHEMA)+"."+q(name); }
	private static RoutinePrivilege permission(String name,String privilege,String grantee) {
		return new RoutinePrivilege().setSchemaName(SCHEMA).setObjectName(name).setPrivilege(privilege).setGranteeName(grantee);
	}
	private static void createRoutines(Connection c) throws SQLException {
		try(var s=c.createStatement()) {
			s.execute("CREATE PROCEDURE "+target(PROC)+" AS SELECT CAST(11 AS int) AS value");
			s.execute("CREATE FUNCTION "+target("scalar")+"() RETURNS int AS BEGIN RETURN 12 END");
			s.execute("CREATE FUNCTION "+target("inline")+"() RETURNS TABLE AS RETURN (SELECT CAST(13 AS int) AS value)");
			s.execute("CREATE FUNCTION "+target("multi")+"() RETURNS @r TABLE(value int) AS BEGIN INSERT @r VALUES(14); RETURN END");
		}
	}
	@ParameterizedTest
	@ValueSource(strings={"2017-latest","2025-latest","2025-latest-cs"})
	void replaysNativeRoutineStatesAndGrantors(String version) throws Exception {
		try(var db=new MSSQLServerContainer("mcr.microsoft.com/mssql/server:"+version.replace("-cs",""))
				.acceptLicense().withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(1433))))) {
			db.start();
			try(var c=db.createConnection("");var s=c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_ROUTINE_GRANTS"+(version.endsWith("-cs")?" COLLATE Latin1_General_100_CS_AS":""));
				s.execute("USE SQLAPP_ROUTINE_GRANTS"); s.execute("CREATE SCHEMA "+q(SCHEMA)); s.execute("CREATE SCHEMA other");
				createRoutines(c); s.execute("CREATE PROCEDURE other."+q(PROC)+" AS SELECT 21");
				s.execute("CREATE TABLE "+target("keep")+"(id int)");
				for(String name:List.of("allowed","denied","grantor","downstream","limited","from_limited","tx_user"))
					s.execute("CREATE USER "+q(name)+" WITHOUT LOGIN");
				SqlServerRoles.create(c,"routine_role");
				SqlServerRoles.addMember(c,"routine_role","allowed"); SqlServerRoles.addMember(c,"routine_role","denied");
				SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","routine_role"));
				SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","denied").setState(PrivilegeState.Deny));
				SqlServerPermissions.apply(c,permission("scalar","EXECUTE","allowed"));
				SqlServerPermissions.apply(c,permission("inline","SELECT","allowed"));
				SqlServerPermissions.apply(c,permission("multi","SELECT","allowed"));
				final var grantOption=permission(PROC,"EXECUTE","grantor").setGrantable(true);
				SqlServerPermissions.apply(c,grantOption);
				SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","downstream").setGrantorName("grantor"));
				assertThrows(SQLException.class,()->SqlServerPermissions.revoke(c,grantOption));
				SqlServerPermissions.apply(c,new ObjectPrivilege().setSchemaName(SCHEMA).setObjectName("keep").setPrivilege("SELECT").setGranteeName("allowed"));
				s.execute("GRANT EXECUTE ON OBJECT::other."+q(PROC)+" TO allowed");
				System.out.println("SQL Server routine permissions: "+c.getMetaData().getDatabaseProductVersion()+"; JDBC "+c.getMetaData().getDriverVersion()+"; "+version);
				verify(c);
				final var dialect=DialectResolver.getInstance().getDialect(c);
				final var reader=assertInstanceOf(SqlServer2005RoutinePrivilegeReader.class,dialect.getCatalogReader().getRoutinePrivilegeReader());
				reader.setSchemaName(SCHEMA);
				final var queries=new ArrayList<String>(); final var rows=reader.getAll(counting(c,queries));
				assertEquals(1,queries.size(),queries.toString());
				assertEquals(java.util.Set.of("P","FN","IF","TF"),rows.stream().map(p->p.getSpecifics().get("OBJECT_TYPE")).collect(java.util.stream.Collectors.toSet()));
				assertTrue(rows.stream().allMatch(p->SCHEMA.equals(p.getSchemaName())));
				assertTrue(rows.stream().anyMatch(p->p.getState()==PrivilegeState.Deny));
				assertTrue(rows.stream().anyMatch(p->p.isGrantable()));
				assertTrue(rows.stream().anyMatch(p->"downstream".equals(p.getGranteeName())&&"grantor".equals(p.getGrantorName())));
				final var objectReader=dialect.getCatalogReader().getObjectPrivilegeReader(); objectReader.setSchemaName(SCHEMA);
				assertEquals(List.of("keep"),objectReader.getAll(c).stream().map(p->p.getObjectName()).distinct().toList());
				reader.setObjectName(PROC); assertTrue(reader.getAll(c).stream().allMatch(p->PROC.equals(p.getObjectName())));
				reader.setObjectName(PROC+"' OR 1=1 --"); assertTrue(reader.getAll(c).isEmpty()); reader.setObjectName(null);
				reader.setSchemaName("other"); assertEquals(1,reader.getAll(c).size()); reader.setSchemaName(SCHEMA);
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(c,permission("keep","SELECT","allowed")));
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(c,permission(PROC,"SELECT","allowed")));
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(c,permission("inline","EXECUTE","allowed")));
				assertThrows(IllegalArgumentException.class,()->SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","allowed").setCatalogName("master")));
				c.setAutoCommit(false); SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","tx_user")); c.rollback();
				assertTrue(reader.getAll(c).stream().noneMatch(p->"tx_user".equals(p.getGranteeName()))); c.rollback(); c.setAutoCommit(true);
				c.setAutoCommit(false); SqlServerPermissions.revoke(c,permission("scalar","EXECUTE","allowed")); c.rollback();
				verify(c); c.rollback(); c.setAutoCommit(true);
				s.execute("EXECUTE AS USER='limited'");
				try { assertThrows(SQLException.class,()->SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","from_limited"))); }
				finally { s.execute("REVERT"); }
				SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","limited").setGrantable(true));
				s.execute("EXECUTE AS USER='limited'");
				try { SqlServerPermissions.apply(c,permission(PROC,"EXECUTE","from_limited")); }
				finally { s.execute("REVERT"); }
				final Catalog catalog=new Catalog("SQLAPP_ROUTINE_GRANTS");
				for(var p:reader.getAll(c)) catalog.getRoutinePrivileges().add(p);
				final Catalog replay=SchemaUtils.readXml(new StringReader(catalog.asXml()));
				s.execute("DROP PROCEDURE "+target(PROC));
				for(String name:List.of("scalar","inline","multi")) s.execute("DROP FUNCTION "+target(name));
				createRoutines(c);
				final var ordered=new ArrayList<>(replay.getRoutinePrivileges());
				ordered.sort(Comparator.comparingInt(p->"dbo".equals(p.getGrantorName())?0:1));
				for(var p:ordered) SqlServerPermissions.apply(c,p);
				verify(c); assertEquals(catalog.getRoutinePrivileges().size(),reader.getAll(c).size());
				final var cascade=permission(PROC,"EXECUTE","grantor").setGrantorName("dbo"); cascade.getSpecifics().put("CASCADE","true");
				SqlServerPermissions.revoke(c,cascade);
				assertTrue(reader.getAll(c).stream().noneMatch(p->"downstream".equals(p.getGranteeName())));
				if(version.endsWith("-cs")) {
					s.execute("CREATE PROCEDURE "+target("CaseP")+" AS SELECT 1"); s.execute("CREATE PROCEDURE "+target("casep")+" AS SELECT 2");
					SqlServerPermissions.apply(c,permission("CaseP","EXECUTE","allowed")); SqlServerPermissions.apply(c,permission("casep","EXECUTE","allowed"));
					reader.setObjectName("CaseP"); assertEquals(List.of("CaseP"),reader.getAll(c).stream().map(p->p.getObjectName()).toList());
				}
				assertTrue(c.getAutoCommit()); assertEquals("SQLAPP_ROUTINE_GRANTS",c.getCatalog());
			}
		}
	}
	private static void verify(Connection c) throws SQLException {
		try(var s=c.createStatement()) {
			s.execute("EXECUTE AS USER='allowed'");
			try {
				for(var query:List.of("EXEC "+target(PROC),"SELECT "+target("scalar")+"()","SELECT value FROM "+target("inline")+"()","SELECT value FROM "+target("multi")+"()"))
					try(var rows=s.executeQuery(query)) { assertTrue(rows.next()); assertTrue(rows.getInt(1)>=11); }
			} finally { s.execute("REVERT"); }
			s.execute("EXECUTE AS USER='denied'");
			try { assertThrows(SQLException.class,()->s.executeQuery("EXEC "+target(PROC))); }
			finally { s.execute("REVERT"); }
		}
	}
	private static Connection counting(Connection c,List<String> queries) {
		return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
			if(method.getName().equals("prepareStatement")&&args[0] instanceof String sql&&sql.contains("FROM sys.database_permissions perm")) queries.add(sql);
			try { return method.invoke(c,args); } catch(InvocationTargetException e) { throw e.getCause(); }
		});
	}
}
