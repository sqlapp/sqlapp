/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.mysql.cj.jdbc.MysqlDataSource;
import org.testcontainers.mysql.MySQLContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.index.*;

/** Disposable local servers only. Checks the normal command path and native safety boundaries. */
class MySqlIndexMaintenanceDockerTest {
	@TempDir Path directory;
	private static final String SCHEMA="idx`日本語", TABLE="Orders`日本語";
	private static String q(String s) { return "`"+s.replace("`","``")+"`"; }
	private static String target() { return q(SCHEMA)+"."+q(TABLE); }

	@ParameterizedTest
	@ValueSource(strings={"5.7","8.0","8.4","9","5.7-case1","8.4-case1"})
	void rebuildsOncePerTableAndReportsFailures(String image) throws Exception {
		try (var db=new MySQLContainer("mysql:"+image.replace("-case1",""))
				.withUrlParam("sslMode","DISABLED").withUrlParam("allowPublicKeyRetrieval","true")
				.withUrlParam("characterEncoding","UTF-8").withUrlParam("connectionCollation","utf8mb4_unicode_ci")
				.withUrlParam("socketTimeout","20000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(3306))))) {
			if (image.endsWith("case1")) db.withCommand("--lower-case-table-names=1");
			db.start();
			var source=source(db,"root",db.getPassword());
			try(var c=source.getConnection();var sql=c.createStatement()) {
				System.out.println("MySQL index maintenance: "+c.getMetaData().getDatabaseProductVersion()+"; "+image+"; JDBC "+c.getMetaData().getDriverVersion());
				sql.execute("CREATE DATABASE "+q(SCHEMA));
				sql.execute("CREATE TABLE "+target()+" (id INT AUTO_INCREMENT PRIMARY KEY, value VARCHAR(40) UNIQUE, g INT AS (CHAR_LENGTH(value)) VIRTUAL, CONSTRAINT ck CHECK(CHAR_LENGTH(value)>0)) ENGINE=InnoDB COMMENT='preserve me'");
				sql.execute("INSERT INTO "+target()+"(id,value) VALUES(99,'old'),(100,'another')");
				sql.execute("CREATE TABLE "+q(SCHEMA)+".not_innodb (id INT) ENGINE=MyISAM");
				sql.execute("CREATE TABLE "+q(SCHEMA)+".partitioned (id INT PRIMARY KEY) ENGINE=InnoDB PARTITION BY HASH(id) PARTITIONS 2");
				sql.execute("CREATE TABLE "+q(SCHEMA)+".aux (id INT) ENGINE=InnoDB");
				sql.execute("CREATE TABLE "+q(SCHEMA)+".café (id INT) ENGINE=InnoDB");
			}
			Path threshold=directory.resolve("threshold.yaml");
			Files.writeString(threshold,"indexes:\n  - id: automatic\n    tables: ['"+SCHEMA+"."+TABLE+"']\n");
			var unsupported=planner(source,threshold,directory.resolve("threshold.json"));
			unsupported.setFailOnProblems(false);unsupported.run();
			assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED,unsupported.getIndexResults().getFirst().status());
			assertTrue(unsupported.getIndexResults().getFirst().issues().stream().anyMatch(i->i.message().contains("strategy: REBUILD")));
			Path policy=policy("REQUIRED");
			Path plan=directory.resolve("plan.json");
			var planner=planner(source,policy,plan);planner.run();
			var result=planner.getIndexResults().getFirst();
			assertEquals(IndexPolicyResult.Status.CHANGES,result.status());
			assertEquals(1,result.items().size());
			var item=result.items().getFirst();
			assertEquals(IndexMeasurement.IndexKind.TABLE,item.measurement().kind());
			assertFalse(item.measurement().measured());
			assertTrue(item.online());
			assertFalse(item.resumable());
			assertTrue(Files.readString(plan).contains("\"TABLE\""));
			assertTrue(Files.readString(plan).matches("(?s).*\\\"fragmentation\\\"\\s*:\\s*null.*"));
			assertTrue(Files.readString(plan).matches("(?s).*\\\"pageCount\\\"\\s*:\\s*null.*"));
			var apply=apply(source,policy,plan);apply.run();
			assertStatus(apply,IndexItemResult.Status.APPLIED);
			assertTrue(apply.getIndexResult().results().getFirst().executedSql().endsWith("FORCE, ALGORITHM=INPLACE, LOCK=NONE"));
			try(var c=source.getConnection();var sql=c.createStatement()) {
				try(var rows=sql.executeQuery("SELECT COUNT(*),SUM(g),MIN(id) FROM "+target())) {
					assertTrue(rows.next());assertEquals(2,rows.getInt(1));assertEquals(10,rows.getInt(2));assertEquals(99,rows.getInt(3));
				}
				try(var ddl=sql.executeQuery("SHOW CREATE TABLE "+target())) {
					assertTrue(ddl.next());String text=ddl.getString(2);assertTrue(text.contains("preserve me"));assertTrue(text.contains("AUTO_INCREMENT=101"));if(c.getMetaData().getDatabaseMajorVersion()>=8) assertTrue(text.contains("CHECK"));assertTrue(text.contains("UNIQUE"));
				}
				// The cooperative run lock is shared with other maintenance kinds.
				var dialect=DialectResolver.getInstance().getDialect(c);
				var support=dialect.createIndexMaintenanceSupport();
				assertTrue(support.tables(c).stream().anyMatch(t->t.tableName().equals("aux")));
				assertTrue(support.tables(c).stream().noneMatch(t->List.of("partitioned","not_innodb").contains(t.tableName())));
				var other=support.tables(c).stream().filter(t->t.tableName().equals("aux")).findFirst().orElseThrow();
				var table=support.tables(c).stream().filter(t->t.schemaName().equalsIgnoreCase(SCHEMA)&&t.tableName().equalsIgnoreCase(TABLE)).findFirst().orElseThrow();
				int[] queries={0};
				Connection counted=(Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
					if(method.getName().equals("prepareStatement")) queries[0]++;
					try{return method.invoke(c,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
				});
				assertEquals(2,support.measure(counted,List.of(table.id(),other.id()),IndexPolicy.ScanMode.LIMITED).size());
				assertEquals(2,queries[0],"set-based inventory, independent of table and index count");
				var session=dialect.createMaintenanceSessionSupport();assertTrue(session.tryLockSession(c,table));
				try { var busy=apply(source,policy,null);busy.run();assertStatus(busy,IndexItemResult.Status.DEFERRED_CONCURRENT); }
				finally {session.unlockSession(c,table);}
				var saved=session.setSessionTimeouts(c,java.time.Duration.ofMillis(1200),java.time.Duration.ofSeconds(3));
				try(var rows=sql.executeQuery("SELECT @@SESSION.lock_wait_timeout")) {assertTrue(rows.next());assertEquals(2,rows.getInt(1));}
				assertTrue(session.restoreSessionSettings(c,saved));
				// Temporary shadows are absent from old TABLES catalogs: verify with SHOW CREATE.
				sql.execute("SET @sqlapp_saved_mode = @@SESSION.sql_mode");
				sql.execute("SET SESSION sql_mode = 'ANSI_QUOTES,NO_BACKSLASH_ESCAPES'");
				sql.execute("SET SESSION sql_quote_show_create = 0");
				sql.execute("CREATE TEMPORARY TABLE "+target()+"(id INT) ENGINE=InnoDB");
				var fresh=IndexPlanner.decide(new IndexPolicy("p",List.of("t"),IndexPolicy.Strategy.REBUILD),support.environment(c),support.measure(c,List.of(table.id()),IndexPolicy.ScanMode.LIMITED).getFirst());
				try(var statement=c.createStatement()) { assertThrows(SQLException.class,()->support.execute(c,statement,fresh,support.rebuild(fresh,IndexPolicy.Rebuild.DEFAULT,1),java.time.Duration.ofSeconds(3))); }
				sql.execute("DROP TEMPORARY TABLE "+target());
				sql.execute("SET SESSION sql_mode = @sqlapp_saved_mode");
				sql.execute("SET SESSION sql_quote_show_create = 1");
				// Holding a metadata lock forces a recorded failure rather than silent fallback.
				c.setAutoCommit(false);sql.executeQuery("SELECT * FROM "+target()+" FOR UPDATE").close();
				try {var locked=apply(source,policy,null);locked.setLockTimeout(java.time.Duration.ofSeconds(1));assertThrows(Exception.class,locked::run);assertStatus(locked,IndexItemResult.Status.FAILED);}
				finally {c.rollback();c.setAutoCommit(true);}
				// An expected ID cannot authorize rebuilding a different table after DROP/CREATE.
				sql.execute("DROP TABLE "+target());sql.execute("CREATE TABLE "+target()+"(id INT PRIMARY KEY) ENGINE=InnoDB");
				try(var statement=c.createStatement()) {assertThrows(SQLException.class,()->support.execute(c,statement,fresh,support.rebuild(fresh,IndexPolicy.Rebuild.DEFAULT,1),java.time.Duration.ofSeconds(3)));}
			}
			Path offline=policy("OFF");var denied=apply(source,offline,null);denied.run();assertStatus(denied,IndexItemResult.Status.NOT_ALLOWED);
			var allowed=apply(source,offline,null);
			allowed.setAllowedOperations(java.util.Set.of(dev.sqlapp.data.db.maintenance.MaintenanceOperation.INDEX_REBUILD_OFFLINE));
			allowed.run();assertStatus(allowed,IndexItemResult.Status.APPLIED);
			assertTrue(allowed.getIndexResult().results().getFirst().executedSql().endsWith("LOCK=EXCLUSIVE"));
			try(var c=source.getConnection();var sql=c.createStatement()) {
				sql.execute("CREATE USER limited IDENTIFIED BY 'secret'");
				sql.execute("GRANT SELECT ON "+q(SCHEMA)+".* TO limited");
				sql.execute("GRANT SELECT ON test.* TO limited");
			}
			var limited=source(db,"limited","secret");
			var noProcess=planner(limited,policy,directory.resolve("denied.json"));noProcess.setFailOnProblems(false);noProcess.run();
			assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED,noProcess.getIndexResults().getFirst().status());
			assertTrue(noProcess.getIndexResults().getFirst().issues().stream().anyMatch(i->i.message().contains("PROCESS")));
			assertFalse(noProcess.getIndexResults().getFirst().issues().stream().anyMatch(i->i.code()==IndexPlanIssue.Code.TABLE_NOT_FOUND));
			try(var c=source.getConnection();var sql=c.createStatement()) {sql.execute("GRANT PROCESS ON *.* TO limited");}
			var noAlter=apply(limited,policy,null);assertThrows(Exception.class,noAlter::run);assertStatus(noAlter,IndexItemResult.Status.FAILED);
			Path unsupportedName=directory.resolve("unsupported-name.yaml");
			Files.writeString(unsupportedName,"indexes:\n  - id: selected\n    tables: ['"+SCHEMA+".café']\n    strategy: REBUILD\n");
			var rejected=planner(source,unsupportedName,directory.resolve("unsupported-name.json"));
			rejected.setFailOnProblems(false);rejected.run();
			assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED,rejected.getIndexResults().getFirst().status());
			assertTrue(rejected.getIndexResults().getFirst().issues().stream().anyMatch(i->i.message().contains("compressed case-mapped")));
			try(var c=source.getConnection();var sql=c.createStatement()) {
				sql.execute("CREATE TABLE "+q(SCHEMA)+".fts (id INT PRIMARY KEY, body TEXT, FULLTEXT(body)) ENGINE=InnoDB");
				sql.execute("INSERT INTO "+q(SCHEMA)+".fts VALUES (1,'preserve text')");
			}
			Path unsupportedOnline=directory.resolve("unsupported-online.yaml");
			Files.writeString(unsupportedOnline,"indexes:\n  - id: selected\n    tables: ['"+SCHEMA+".fts']\n    strategy: REBUILD\n    rebuild: {online: REQUIRED, resumable: OFF}\n");
			var onlineFailure=apply(source,unsupportedOnline,null);
			assertThrows(Exception.class,onlineFailure::run);assertStatus(onlineFailure,IndexItemResult.Status.FAILED);
			assertTrue(onlineFailure.getIndexResult().results().getFirst().executedSql().endsWith("LOCK=NONE"));
		}
	}

	private Path policy(String online) throws Exception {
		Path path=directory.resolve(UUID.randomUUID()+".yaml");
		Files.writeString(path,"indexes:\n  - id: selected\n    tables: ['"+SCHEMA+"."+TABLE+"']\n    strategy: REBUILD\n    rebuild: {online: "+online+", resumable: OFF}\n    statementTimeout: PT10S\n");return path;
	}
	private static MysqlDataSource source(MySQLContainer db,String user,String password) throws Exception {
		var source=new MysqlDataSource();source.setURL(db.getJdbcUrl());source.setUser(user);source.setPassword(password);return source;
	}
	private static PlanMaintenanceCommand planner(DataSource source,Path policy,Path plan) {
		var c=new PlanMaintenanceCommand();c.setDataSource(source);c.setPolicyFile(policy.toFile());c.setOutputFile(plan.toFile());return c;
	}
	private ApplyMaintenanceCommand apply(DataSource source,Path policy,Path plan) {
		var c=new ApplyMaintenanceCommand();c.setDataSource(source);c.setPolicyFile(policy.toFile());c.setRunDirectory(directory.resolve(UUID.randomUUID().toString()).toFile());if(plan!=null)c.setApprovedPlanFile(plan.toFile());return c;
	}
	private static void assertStatus(ApplyMaintenanceCommand command,IndexItemResult.Status status) {
		assertEquals(1,command.getIndexResult().results().size());var result=command.getIndexResult().results().getFirst();assertEquals(status,result.status(),result.message());
	}
}
