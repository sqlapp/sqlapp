/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.*;
import static dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.mysql.cj.jdbc.MysqlDataSource;
import org.testcontainers.mysql.MySQLContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlTablePublicationProvider;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;

/** Owns each disposable local database; no external bindings are used. */
class MySqlTablePublicationLifecycleDockerTest {
	@TempDir Path directory;
	private static final String SCHEMA="pub`日本語";
	private static String q(final String s) { return "`"+s.replace("`","``")+"`"; }
	private static String name(final Table t) { return q(t.getSchemaName())+"."+q(t.getName()); }
	private static Table table(final String s) { return new Table(s).setSchemaName(SCHEMA); }

	@ParameterizedTest
	@ValueSource(strings={"5.7","8.0.11","8.0","8.4","9","8.4-case1"})
	void publishesAndGuardsOwnedTables(final String image) throws Exception {
		final String version=image.replace("-case1","");
		try (var db=new MySQLContainer("mysql:"+version).withUrlParam("sslMode","DISABLED").withUrlParam("allowPublicKeyRetrieval","true")
				.withUrlParam("characterEncoding","UTF-8").withUrlParam("connectionCollation","utf8mb4_unicode_ci")
				.withUrlParam("connectTimeout","5000").withUrlParam("socketTimeout","15000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(3306))))) {
			if (image.endsWith("case1")) db.withCommand("--lower-case-table-names=1");
			db.start();
			final var source=source(db,"root",db.getPassword());
			try (var c=source.getConnection(); var sql=c.createStatement()) {
				final var dialect=DialectResolver.getInstance().getDialect(c);
				System.out.println("MySQL publication verification: "+c.getMetaData().getDatabaseProductVersion()+"; "+image+"; JDBC "+c.getMetaData().getDriverVersion());
				if (version.equals("5.7")) {
					assertThrows(IllegalArgumentException.class,() -> TablePublicationProvider.resolve(dialect));
					assertThrows(IllegalArgumentException.class,() -> new MySqlTablePublicationProvider().inspect(c,List.of()));
					return;
				}
				final var provider=TablePublicationProvider.resolve(dialect);
				sql.execute("CREATE DATABASE "+q(SCHEMA));
				sql.execute("SET SESSION sql_mode='ANSI_QUOTES,NO_BACKSLASH_ESCAPES'");
				sql.execute("SET SESSION sql_quote_show_create=0, time_zone='+03:00', lock_wait_timeout=17");
				final var context=sessionContext(c);
				final var target=table("Target`日本語"); final var stage=table("Stage`日本語");
				sql.execute("CREATE TABLE "+name(target)+" (id INT AUTO_INCREMENT PRIMARY KEY, label VARCHAR(50) UNIQUE DEFAULT 'AUTO_INCREMENT=123', g INT AS (CHAR_LENGTH(label)) VIRTUAL) ENGINE=InnoDB COMMENT='AUTO_INCREMENT=77'");
				sql.execute("INSERT INTO "+name(target)+"(id,label) VALUES(99,'old')");
				sql.execute("CREATE VIEW "+q(SCHEMA)+".dependent AS SELECT id FROM "+name(target));
				final var original=provider.inspect(c,List.of(target)).get(identity(target));
				provider.createStage(c,target,stage);
				sql.execute("INSERT INTO "+name(stage)+"(id,label) VALUES(1,'new'),(2,'more')");
				final int[] queries={0};
				final var snapshots=provider.inspect(intercept(c,null,queries),List.of(target,stage));
				assertEquals(12,queries[0]);
				final var staged=snapshots.get(identity(stage));
				assertEquals(context,sessionContext(c));
				assertEquals(original,snapshots.get(identity(target)));
				assertEquals(original.structureFingerprint(),staged.structureFingerprint());
				assertThrows(IllegalStateException.class,() -> provider.dropStage(c,stage,original.objectId()));
				provider.publish(c,target,stage,original,staged);
				assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+name(target)));
				assertEquals(99,scalar(c,"SELECT id FROM "+name(stage)));
				assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+q(SCHEMA)+".dependent"));
				assertThrows(IllegalStateException.class,() -> provider.publish(c,target,stage,original,staged));
				provider.dropStage(c,stage,original.objectId());
				provider.dropStage(c,stage,original.objectId());
				assertTrue(provider.inspect(c,List.of(stage)).isEmpty());
				provider.createStage(c,target,stage);
				final var before=provider.inspect(c,List.of(target,stage));
				sql.execute("ALTER TABLE "+name(target)+" ADD COLUMN changed INT");
				assertThrows(IllegalStateException.class,() -> provider.publish(c,target,stage,before.get(identity(target)),before.get(identity(stage))));
				assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+name(target)));
				provider.dropStage(c,stage,before.get(identity(stage)).objectId());
				sql.execute("CREATE TEMPORARY TABLE "+name(target)+" (id INT)");
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target)));
				sql.execute("DROP TEMPORARY TABLE "+name(target));
				c.setAutoCommit(false);
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target)));
				c.rollback(); c.setAutoCommit(true);
				sql.execute("START TRANSACTION");
				sql.execute("INSERT INTO "+name(target)+"(id,label) VALUES(888,'pending')");
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target)));
				sql.execute("ROLLBACK");
				assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+name(target)));
				sql.execute("XA START 'sqlapp_publication_guard'");
				try { assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target))); }
				finally { sql.execute("XA END 'sqlapp_publication_guard'"); sql.execute("XA ROLLBACK 'sqlapp_publication_guard'"); }
				assertThrows(IllegalArgumentException.class,() -> provider.createStage(c,target,new Table("x").setSchemaName("test")));
				assertThrows(IllegalArgumentException.class,() -> provider.createStage(c,target,target));
				for (final String ddl : List.of("CREATE TABLE "+q(SCHEMA)+".myisam(id INT) ENGINE=MyISAM","CREATE TABLE "+q(SCHEMA)+".part(id INT) ENGINE=InnoDB PARTITION BY HASH(id) PARTITIONS 2")) sql.execute(ddl);
				for (final String unsupported : List.of("myisam","part","dependent")) assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(table(unsupported))));
				sql.execute("CREATE TABLE "+q(SCHEMA)+".aux(id INT) ENGINE=InnoDB");
				assertEquals(1,provider.inspect(c,List.of(table("aux"))).size());
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(table("café"))));
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target,target.clone())));
				if (dialect instanceof dev.sqlapp.data.db.dialect.mysql.MySql8016) {
					sql.execute("CREATE TABLE "+q(SCHEMA)+".checked(id INT, CONSTRAINT keep_name CHECK(id>0)) ENGINE=InnoDB");
					assertTrue(assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(table("checked")))).getMessage().contains("CHECK"));
				}
				sql.execute("CREATE TRIGGER "+q(SCHEMA)+".trg BEFORE INSERT ON "+name(target)+" FOR EACH ROW SET NEW.label='trigger'");
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target)));
				sql.execute("DROP TRIGGER "+q(SCHEMA)+".trg");
				sql.execute("CREATE TABLE test.child(id INT, parent INT, FOREIGN KEY(parent) REFERENCES "+name(target)+"(id)) ENGINE=InnoDB");
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(target)));
				assertThrows(IllegalArgumentException.class,() -> provider.inspect(c,List.of(new Table("child").setSchemaName("test"))));
				sql.execute("DROP TABLE test.child");
				sql.execute("CREATE USER limited@'%' IDENTIFIED BY 'publication-test-only'");
				sql.execute("CREATE USER Limited@'%' IDENTIFIED BY 'publication-test-only'");
				sql.execute("GRANT TRIGGER ON "+q(SCHEMA)+".* TO Limited@'%'");
				sql.execute("GRANT SELECT ON "+q(SCHEMA)+".* TO limited@'%'");
				sql.execute("GRANT PROCESS ON *.* TO limited@'%'");
				try (var limited=source(db,"limited","publication-test-only").getConnection()) {
					assertThrows(IllegalArgumentException.class,() -> provider.inspect(limited,List.of(target)));
					sql.execute("GRANT TRIGGER ON "+q(SCHEMA)+".* TO limited@'%'");
					assertEquals(1,provider.inspect(limited,List.of(target)).size());
					assertThrows(SQLException.class,() -> provider.createStage(limited,target,table("denied")));
					sql.execute("REVOKE PROCESS ON *.* FROM limited@'%'");
				}
				try (var limited=source(db,"limited","publication-test-only").getConnection()) {
					assertThrows(SQLException.class,() -> provider.inspect(limited,List.of(target)));
				}
				concurrencyAndFailures(provider,source,c);
				assertEquals(context,sessionContext(c));
				if (version.equals("8.0.11") || version.equals("8.0") || version.equals("9")) {
					// Generic transfer checkpoints need a selected default database.
					source.setURL(db.getJdbcUrl());
					highLevel(source,c);
				}
			}
		}
	}

	private void concurrencyAndFailures(final TablePublicationProvider provider, final MysqlDataSource source, final Connection c) throws Exception {
		final var target=table("race"); final var stage=table("race_stage");
		try (var sql=c.createStatement()) { sql.execute("CREATE TABLE "+name(target)+"(id INT PRIMARY KEY) ENGINE=InnoDB"); sql.execute("INSERT INTO "+name(target)+" VALUES(99)"); }
		provider.createStage(c,target,stage);
		try (var sql=c.createStatement()) { sql.execute("INSERT INTO "+name(stage)+" VALUES(1)"); }
		final var before=provider.inspect(c,List.of(target,stage));
		final var entered=new CountDownLatch(1); final var release=new CountDownLatch(1);
		try (var executor=Executors.newSingleThreadExecutor(); var other=source.getConnection()) {
			final var first=executor.submit(() -> {
				try (var separate=source.getConnection()) {
					provider.publish(intercept(separate,s -> { if (s.startsWith("RENAME TABLE ")) { entered.countDown(); try { if (!release.await(20,TimeUnit.SECONDS)) throw new IllegalStateException("test wait timed out"); } catch (InterruptedException e) { throw new IllegalStateException(e); } } },null),target,stage,before.get(identity(target)),before.get(identity(stage)));
				} return true;
			});
			assertTrue(entered.await(20,TimeUnit.SECONDS));
			try { assertThrows(SQLException.class,() -> provider.publish(other,target,stage,before.get(identity(target)),before.get(identity(stage)))); }
			finally { release.countDown(); }
			assertTrue(first.get(20,TimeUnit.SECONDS));
		}
		assertEquals(1,scalar(c,"SELECT id FROM "+name(target)));
		assertEquals(99,scalar(c,"SELECT id FROM "+name(stage)));
		final var reverse=provider.inspect(c,List.of(target,stage));
		try (var held=source.getConnection(); var sql=held.createStatement()) {
			held.setAutoCommit(false); sql.executeQuery("SELECT * FROM "+name(target)+" FOR UPDATE").close();
			assertThrows(SQLException.class,() -> provider.publish(c,target,stage,reverse.get(identity(target)),reverse.get(identity(stage))));
			held.rollback();
		}
		assertEquals(reverse,provider.inspect(c,List.of(target,stage)));
		// Noncooperating late DDL bypasses advisory locks: retain the old target and
		// report an uncertain publication, never automatically remove evidence.
		try (var external=source.getConnection()) {
			assertThrows(SQLException.class,() -> provider.publish(intercept(c,s -> {
				if (s.startsWith("RENAME TABLE ")) try (var sql=external.createStatement()) {
					sql.execute("DROP TABLE "+name(stage)); sql.execute("CREATE TABLE "+name(stage)+" LIKE "+name(target)); sql.execute("INSERT INTO "+name(stage)+" VALUES(777)");
				} catch (SQLException e) { throw new IllegalStateException(e); }
			},null),target,stage,reverse.get(identity(target)),reverse.get(identity(stage))));
		}
		assertEquals(777,scalar(c,"SELECT id FROM "+name(target)));
		assertEquals(1,scalar(c,"SELECT id FROM "+name(stage)));
		assertThrows(IllegalStateException.class,() -> provider.dropStage(c,stage,reverse.get(identity(stage)).objectId()));
	}

	private void highLevel(final MysqlDataSource target, final Connection c) throws Exception {
		final var source=new org.hsqldb.jdbc.JDBCDataSource(); source.setUrl("jdbc:hsqldb:mem:publication_"+UUID.randomUUID()); source.setUser("SA"); source.setPassword("");
		try {
			try (var input=source.getConnection(); var sql=input.createStatement()) { sql.execute("CREATE TABLE INPUT(ID INTEGER PRIMARY KEY)"); sql.execute("INSERT INTO INPUT VALUES(1),(2)"); }
			try (var sql=c.createStatement()) { sql.execute("CREATE TABLE "+q(SCHEMA)+".INPUT(ID INT PRIMARY KEY) ENGINE=InnoDB"); sql.execute("INSERT INTO "+q(SCHEMA)+".INPUT VALUES(99)"); }
			final Path job=Files.writeString(directory.resolve("job-"+UUID.randomUUID()+".yaml"),"""
				formatVersion: 1
				source: src
				target: dst
				sourceSchema: PUBLIC
				targetSchema: '%s'
				tables: [INPUT]
				schemaMode: REQUIRE_EXISTING
				targetPreparation: TABLE_REPLACE
				verify: true
				insertMethod: JDBC_BATCH
				""".formatted(SCHEMA));
			final var service=new TransferJobExecutionService();
			final var bindings=Map.of("src",source,"dst",target);
			final var review=service.review(job,bindings,Files.createDirectory(directory.resolve("review-"+UUID.randomUUID())));
			final var outcome=service.execute(review,bindings);
			assertEquals("COMPLETE",outcome.phase().name());
			assertEquals("CLEANED",outcome.tableReplacement().tables().getFirst().state().name());
			assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+q(SCHEMA)+".INPUT"));
			assertTrue(Files.readString(Path.of(outcome.tableReplacement().journalFile())).contains("CLEANED"));
			final var failing=(javax.sql.DataSource)Proxy.newProxyInstance(javax.sql.DataSource.class.getClassLoader(),new Class<?>[] {javax.sql.DataSource.class},(p,m,a) -> {
				try {
					final Object value=m.invoke(target,a);
					if (!(value instanceof Connection opened)) return value;
					return intercept(opened,s -> { if (s.toUpperCase(java.util.Locale.ROOT).contains("INSERT") && s.contains("SQLAPP_PUB_")) throw new IllegalStateException("owned test copy failure"); },null);
				} catch (InvocationTargetException e) { throw e.getCause(); }
			});
			final var failureBindings=Map.of("src",source,"dst",failing);
			final var failedReview=service.review(job,failureBindings,Files.createDirectory(directory.resolve("failed-review-"+UUID.randomUUID())));
			final var failure=assertThrows(TransferJobExecutionService.ExecutionException.class,() -> service.execute(failedReview,failureBindings));
			assertEquals("COPY",failure.outcome().phase().name());
			assertEquals("STAGED",failure.outcome().tableReplacement().tables().getFirst().state().name());
			assertEquals(2,scalar(c,"SELECT COUNT(*) FROM "+q(SCHEMA)+".INPUT"));
			// Lose the acknowledgment after the server actually publishes: retain old
			// rows and a current UNCERTAIN journal instead of pretending to roll back.
			try (var input=source.getConnection(); var sql=input.createStatement()) { sql.execute("UPDATE INPUT SET ID=ID+6"); }
			final var lostAck=(javax.sql.DataSource)Proxy.newProxyInstance(javax.sql.DataSource.class.getClassLoader(),new Class<?>[] {javax.sql.DataSource.class},(p,m,a) -> {
				try {
					final Object value=m.invoke(target,a);
					return value instanceof Connection opened ? intercept(opened,null,null,true) : value;
				} catch (InvocationTargetException e) { throw e.getCause(); }
			});
			final var uncertainBindings=Map.of("src",source,"dst",lostAck);
			final var uncertainReview=service.review(job,uncertainBindings,Files.createDirectory(directory.resolve("uncertain-review-"+UUID.randomUUID())));
			final var uncertain=assertThrows(TransferJobExecutionService.ExecutionException.class,() -> service.execute(uncertainReview,uncertainBindings));
			assertEquals("FINALIZATION",uncertain.outcome().phase().name());
			final var publication=uncertain.outcome().tableReplacement();
			final var retained=publication.tables().getFirst();
			assertEquals("UNCERTAIN",retained.state().name()); assertTrue(publication.journalCurrent());
			assertTrue(Files.readString(Path.of(publication.journalFile())).contains("UNCERTAIN"));
			assertEquals(15,scalar(c,"SELECT SUM(ID) FROM "+q(SCHEMA)+".INPUT"));
			assertEquals(3,scalar(c,"SELECT SUM(ID) FROM "+q(SCHEMA)+"."+q(retained.target().stage())));
			final var inputTable=table("INPUT"); final var oldTable=table(retained.target().stage());
			final var observed=TablePublicationProvider.resolve(DialectResolver.getInstance().getDialect(c)).inspect(c,List.of(inputTable,oldTable));
			assertEquals(retained.stageObjectId(),observed.get(identity(inputTable)).objectId());
			assertEquals(retained.target().original().objectId(),observed.get(identity(oldTable)).objectId());
		} finally { try (var input=source.getConnection(); var sql=input.createStatement()) { sql.execute("SHUTDOWN"); } }
	}

	private static int scalar(final Connection c, final String query) throws SQLException {
		try (var sql=c.createStatement(); var rows=sql.executeQuery(query)) { assertTrue(rows.next()); return rows.getInt(1); }
	}
	private static List<String> sessionContext(final Connection connection) throws SQLException {
		try (var sql=connection.createStatement(); var rows=sql.executeQuery(
				"SELECT @@SESSION.sql_mode,@@SESSION.sql_quote_show_create,@@SESSION.time_zone,@@SESSION.lock_wait_timeout")) {
			assertTrue(rows.next()); return List.of(rows.getString(1),rows.getString(2),rows.getString(3),rows.getString(4));
		}
	}
	private static MysqlDataSource source(final MySQLContainer db, final String user, final String password) throws SQLException {
		final var source=new MysqlDataSource(); source.setURL(db.getJdbcUrl().replace("/"+db.getDatabaseName(),"/")); source.setUser(user); source.setPassword(password); return source;
	}
	private static Connection intercept(final Connection c, final Consumer<String> before, final int[] queries) {
		return intercept(c,before,queries,false);
	}
	private static Connection intercept(final Connection c, final Consumer<String> before, final int[] queries, final boolean loseRenameAck) {
		return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},(p,m,args) -> {
			try {
				final Object value=m.invoke(c,args);
				if (!(value instanceof Statement)) return value;
				final Class<?> type=m.getReturnType();
				final String prepared=args!=null && args.length>0 && args[0] instanceof String ? (String)args[0] : null;
				return Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[] {type},(sp,sm,sa) -> {
					if (sm.getName().startsWith("execute") && before!=null) {
						final String text=sa!=null && sa.length>0 && sa[0] instanceof String ? (String)sa[0] : prepared;
						if (text!=null) before.accept(text);
					}
					if (sm.getName().equals("executeQuery") && queries!=null) queries[0]++;
					try {
						final Object result=sm.invoke(value,sa);
						final String text=sa!=null && sa.length>0 && sa[0] instanceof String ? (String)sa[0] : prepared;
						if (loseRenameAck && sm.getName().equals("execute") && text!=null && text.startsWith("RENAME TABLE "))
							throw new SQLException("owned test publication acknowledgment lost");
						return result;
					} catch (InvocationTargetException e) { throw e.getCause(); }
				});
			} catch (InvocationTargetException e) { throw e.getCause(); }
		});
	}
}
