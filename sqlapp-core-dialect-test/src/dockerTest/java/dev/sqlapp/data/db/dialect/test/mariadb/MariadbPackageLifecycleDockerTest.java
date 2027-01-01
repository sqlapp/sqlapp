/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.lang.reflect.*;
import java.sql.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.util.MariadbPackages;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Owns disposable local servers. No external database bindings. */
class MariadbPackageLifecycleDockerTest {
	private static final String SCHEMA="pkg`日本語";
	private static String q(String name) {return "`"+name.replace("`","``")+"`";}
	private static String full(String name) {return q(SCHEMA)+"."+q(name);}
	@ParameterizedTest @ValueSource(strings={"10.3","10.5","11.4","11.8","12.1"})
	void readsRecreatesAndReplacesPackages(String version) throws Exception {
		try(var db=new MariaDBContainer("mariadb:"+version).withUrlParam("sslMode","disable")
				.withUrlParam("socketTimeout","20000").withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(3306))))) {
			db.start();var ds=source(db,"root",db.getPassword());
			try(var c=ds.getConnection();var sql=c.createStatement()) {
				System.out.println("MariaDB package verification: "+c.getMetaData().getDatabaseProductVersion()+"; JDBC "+c.getMetaData().getDriverVersion());
				sql.execute("CREATE DATABASE "+q(SCHEMA)+" CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
				for(boolean oracle:version.startsWith("1"+"0")?List.of(true):List.of(true,false)) {
					String name=oracle?"Oracle`日本語":"Psm`日本語";
					sql.execute("SET SESSION sql_mode='"+(oracle?"ORACLE":"")+"'");
					sql.execute(spec(name,oracle));sql.execute(body(name,oracle,7));
					assertEquals(11,value(c,name));
					String expectedMode=scalar(c,"SELECT sql_mode FROM mysql.proc WHERE db='"+SCHEMA+"' AND name='"+name+"' AND type='PACKAGE'");
					sql.execute("SET SESSION sql_mode='"+(oracle?"STRICT_TRANS_TABLES":"ORACLE")+"'");String ambient=scalar(c,"SELECT @@sql_mode");String collation=scalar(c,"SELECT @@collation_connection");
					var dialect=DialectResolver.getInstance().getDialect(c);var sr=dialect.getCatalogReader().getSchemaReader();
					var reader=sr.getPackageReader();reader.setSchemaName(SCHEMA);reader.setObjectName(name);
					int[] queries={0,0,0};Connection counted=counted(c,queries);
					var specs=reader.getAll(counted);assertEquals(1,specs.size());assertEquals(1,queries[0]);assertEquals(1,queries[1]);assertEquals(0,queries[2]);
					var bodies=sr.getPackageBodyReader();bodies.setSchemaName(SCHEMA);bodies.setObjectName(name);var implementations=bodies.getAll(c);assertEquals(1,implementations.size());
					Schema snapshot=new Schema(SCHEMA);snapshot.getPackages().add(specs.getFirst());snapshot.getPackageBodies().add(implementations.getFirst());
					Schema restored=SchemaUtils.readXml(new StringReader(snapshot.asXml()));Package saved=restored.getPackages().get(name);PackageBody savedBody=restored.getPackageBodies().get(name);
					if(expectedMode.isEmpty()) assertEquals("true",saved.getSpecifics().get("mariadb_sql_mode_empty"));else assertEquals(expectedMode,saved.getSpecifics().get("mysql_sql_mode"));assertTrue(String.join("\n",savedBody.getDefinition()).contains("FUNCTION"));
					assertEquals(ambient,scalar(c,"SELECT @@sql_mode"));
					var registry=dialect.createSqlFactoryRegistry();
					MariadbPackages.drop(c,saved);
					assertEquals(2,MariadbPackages.create(c,saved).size());assertEquals(11,value(c,name));
					assertEquals("test",c.getCatalog());assertEquals(ambient,scalar(c,"SELECT @@sql_mode"));assertEquals(collation,scalar(c,"SELECT @@collation_connection"));
					// Body-only replacement leaves the specification and the native grant identities intact.
					savedBody.setDefinition(String.join("\n",savedBody.getDefinition()).replace("RETURN 7+g","RETURN 9+g"));
					MariadbPackages.replaceBody(c,savedBody);assertEquals(13,value(c,name));
					// Specification replacement drops the native body; the high-level entry point restores it.
					MariadbPackages.replace(c,saved);assertEquals(13,value(c,name));
					Package detached=saved.clone().setSchemaName(SCHEMA);
					assertThrows(IllegalArgumentException.class,()->MariadbPackages.replace(c,detached));
					// Preflight a malformed body before changing the specification.
					String good=String.join("\n",savedBody.getDefinition());savedBody.setDefinition("not a CREATE statement");
					assertThrows(IllegalArgumentException.class,()->MariadbPackages.replace(c,saved));assertEquals(13,value(c,name));savedBody.setDefinition(good);
					// A server-side failure still restores SQL mode, default database and collation.
					savedBody.setDefinition(good.replace("RETURN 9+g","INVALID SYNTAX"));
					assertThrows(SQLException.class,()->MariadbPackages.replaceBody(c,savedBody));
					assertEquals(ambient,scalar(c,"SELECT @@sql_mode"));assertEquals(collation,scalar(c,"SELECT @@collation_connection"));assertEquals("test",c.getCatalog());savedBody.setDefinition(good);MariadbPackages.replaceBody(c,savedBody);
					// Ordinary routine readers must not turn package contents into standalone functions/procedures.
					var functions=sr.getFunctionReader();functions.setSchemaName(SCHEMA);assertTrue(functions.getAll(c).isEmpty());
					var procedures=sr.getProcedureReader();procedures.setSchemaName(SCHEMA);assertTrue(procedures.getAll(c).isEmpty());
					sql.execute("SET SESSION sql_mode='ORACLE'");
					for(String kind:List.of("PACKAGE","PACKAGE BODY")) sql.execute("GRANT EXECUTE ON "+kind+" "+full(name)+" TO "+q("root")+"@"+q("%")+" WITH GRANT OPTION");
					var grants=dialect.getCatalogReader().getRoutinePrivilegeReader().getAll(c);
					assertTrue(grants.stream().anyMatch(g->"PACKAGE".equals(g.getSpecifics().get("ROUTINE_KIND"))));
					assertTrue(grants.stream().anyMatch(g->"PACKAGE BODY".equals(g.getSpecifics().get("ROUTINE_KIND"))));
					sql.execute("SET SESSION sql_mode='STRICT_TRANS_TABLES'");
					for(var grant:grants) {
						assertEquals(SCHEMA,grant.getSchemaName());assertEquals(name,grant.getObjectName());
						MariadbPackages.grant(c,grant);
					}

					sql.execute("SET SESSION sql_mode='STRICT_TRANS_TABLES'");
					MariadbPackages.dropBody(c,savedBody);
					assertThrows(SQLException.class,()->value(c,name));
					MariadbPackages.drop(c,saved);
				}
				sql.execute("CREATE USER reader IDENTIFIED BY 'secret'");sql.execute("GRANT SELECT ON test.* TO reader");
				try(var limited=source(db,"reader","secret").getConnection()) {
					var reader=DialectResolver.getInstance().getDialect(limited).getCatalogReader().getSchemaReader().getPackageReader();reader.setSchemaName(SCHEMA);
					assertThrows(RuntimeException.class,()->reader.getAll(limited));
				}
			}
		}
	}
	@org.junit.jupiter.api.Test
	void latin1SourceAndTransactionGuards() throws Exception {
		try(var db=new MariaDBContainer("mariadb:12.1").withUrlParam("sslMode","disable").withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(
				new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(3306))))) {
			db.start();var ds=source(db,"root",db.getPassword());
			try(var c=ds.getConnection();var sql=c.createStatement()) {
				sql.execute("CREATE DATABASE latin_pkg CHARACTER SET latin1 COLLATE latin1_swedish_ci");
				// Connector/J intentionally accepts UTF-8 clients only. Seed original latin1
				// bytes through the container's native client, then read/recreate over JDBC.
				String fixture="SET sql_mode='';\nDELIMITER //\nCREATE PACKAGE latin_pkg.source FUNCTION text_value() RETURNS VARCHAR(30); END//\nCREATE PACKAGE BODY latin_pkg.source FUNCTION text_value() RETURNS VARCHAR(30) RETURN 'é'; END//\nDELIMITER ;\n";
				db.copyFileToContainer(org.testcontainers.images.builder.Transferable.of(fixture.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)),"/tmp/sqlapp-package-latin1.sql");
				var seeded=db.execInContainer("sh","-c","mariadb --user=root --password=\"$MYSQL_ROOT_PASSWORD\" --default-character-set=latin1 < /tmp/sqlapp-package-latin1.sql");
				assertEquals(0,seeded.getExitCode(),seeded.getStderr());
				String expected=scalar(c,"SELECT latin_pkg.source.text_value()");
				var sr=DialectResolver.getInstance().getDialect(c).getCatalogReader().getSchemaReader();
				var headers=sr.getPackageReader();headers.setSchemaName("latin_pkg");var bodies=sr.getPackageBodyReader();bodies.setSchemaName("latin_pkg");
				Schema snapshot=new Schema("latin_pkg");snapshot.getPackages().addAll(headers.getAll(c));snapshot.getPackageBodies().addAll(bodies.getAll(c));
				Schema saved=SchemaUtils.readXml(new StringReader(snapshot.asXml()));var header=saved.getPackages().get("source");
				assertEquals("latin1",header.getSpecifics().get("mysql_character_set_client"));
				MariadbPackages.drop(c,header);MariadbPackages.create(c,header);assertEquals(expected,scalar(c,"SELECT latin_pkg.source.text_value()"));
				c.setAutoCommit(false);try {assertThrows(IllegalArgumentException.class,()->MariadbPackages.replace(c,header));}finally{c.rollback();c.setAutoCommit(true);}
				sql.execute("START TRANSACTION");try{assertThrows(IllegalArgumentException.class,()->MariadbPackages.replace(c,header));}finally{sql.execute("ROLLBACK");}
				sql.execute("ALTER DATABASE latin_pkg CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
				assertThrows(IllegalArgumentException.class,()->MariadbPackages.replace(c,header));assertEquals(expected,scalar(c,"SELECT latin_pkg.source.text_value()"));
				sql.execute("ALTER DATABASE latin_pkg CHARACTER SET latin1 COLLATE latin1_swedish_ci");
				sql.execute("CREATE USER restricted IDENTIFIED BY 'secret'");sql.execute("GRANT SELECT ON test.* TO restricted");sql.execute("GRANT SELECT ON latin_pkg.* TO restricted");
				MariadbPackages.drop(c,header);
				try(var limited=source(db,"restricted","secret").getConnection()) {
					assertThrows(SQLException.class,()->MariadbPackages.create(limited,header));assertEquals("test",limited.getCatalog());
				}
				MariadbPackages.create(c,header);assertEquals(expected,scalar(c,"SELECT latin_pkg.source.text_value()"));
			}
		}
	}

	private static String spec(String name,boolean oracle) {return "CREATE PACKAGE "+full(name)+" SQL SECURITY INVOKER COMMENT '仕様日本語' "+(oracle?"AS FUNCTION answer() RETURN INT; END":"FUNCTION answer() RETURNS INT; END");}
	private static String body(String name,boolean oracle,int number) {return "CREATE PACKAGE BODY "+full(name)+" SQL SECURITY INVOKER COMMENT '本体日本語' "+(oracle?
			"AS g INT := 3; FUNCTION answer() RETURN INT AS BEGIN RETURN "+number+"+g; END; BEGIN g:=g+1; END":
			"DECLARE g INT DEFAULT 3; FUNCTION answer() RETURNS INT BEGIN RETURN "+number+"+g; END; SET g=g+1; END");}
	private static int value(Connection c,String name) throws SQLException {try(var s=c.createStatement();var rs=s.executeQuery("SELECT "+full(name)+"."+q("answer")+"()")){assertTrue(rs.next());return rs.getInt(1);}}
	private static String scalar(Connection c,String query) throws SQLException {try(var s=c.createStatement();var rs=s.executeQuery(query)){assertTrue(rs.next());return rs.getString(1);}}
	private static MariaDbDataSource source(MariaDBContainer db,String user,String password) throws Exception {var ds=new MariaDbDataSource();ds.setUrl(db.getJdbcUrl());ds.setUser(user);ds.setPassword(password);return ds;}
	private static Connection counted(Connection c,int[] count) {
		return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->{
			try {Object result=m.invoke(c,a);if(result instanceof Statement statement) return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{result instanceof PreparedStatement?PreparedStatement.class:Statement.class},(sp,sm,sa)->{
				try {String query=sa!=null&&sa.length>0&&sa[0] instanceof String?(String)sa[0]:a!=null&&a.length>0&&a[0] instanceof String?(String)a[0]:"";
					if(sm.getName().startsWith("execute")){if(query.contains("FROM mysql.proc p"))count[0]++;if(query.contains("information_schema.CHARACTER_SETS"))count[1]++;if(query.toUpperCase().contains("SHOW CREATE"))count[2]++;}
					return sm.invoke(statement,sa);
				}catch(InvocationTargetException e){throw e.getCause();}
			});return result;}catch(InvocationTargetException e){throw e.getCause();}
		});
	}
}
