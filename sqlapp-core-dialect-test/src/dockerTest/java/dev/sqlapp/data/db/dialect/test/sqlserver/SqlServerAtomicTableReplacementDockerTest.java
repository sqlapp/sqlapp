/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Timeout;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;
import dev.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService;
import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;

class SqlServerAtomicTableReplacementDockerTest {
	@TempDir Path directory;
	@ParameterizedTest @ValueSource(strings={"2017-latest","2025-latest"})
	@Timeout(180)
	void locksEmptyTablesAndRollsBackReplacement(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:"+version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(1433))))) {
			db.start();
			try (var c=db.createConnection(""); var other=db.createConnection(""); var s=c.createStatement(); var writer=other.createStatement()) {
				System.out.println("Verified server " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion());
				s.execute("CREATE TABLE dbo.[replace ]] 名] (id int PRIMARY KEY)");
				var tables=List.of(new Table("replace ] 名").setSchemaName("dbo"));
				var dialect=DialectResolver.getInstance().getDialect(c);
				var provider=AtomicTableReplacementProvider.resolve(dialect);
				provider.validate(c); provider.validateTables(c,tables);
				var selected=new ArrayList<>(tables);
				for (int i=0;i<8;i++) {
					s.execute("CREATE TABLE dbo.batch_"+i+" (id int)");
					selected.add(new Table("batch_"+i).setSchemaName("dbo"));
				}
				var count=new AtomicInteger();
				provider.validateTables(CountingJdbc.wrap(c,sql->sql.contains("FROM sys.tables t"),count),selected);
				assertEquals(1,count.get());
				c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE); c.setAutoCommit(false);
				for (var sql:provider.lockSql(dialect,tables)) s.execute(sql);
				writer.execute("SET LOCK_TIMEOUT 300");
				assertThrows(SQLException.class,()->writer.executeUpdate("INSERT dbo.[replace ]] 名] VALUES (2)"));
				s.executeUpdate("INSERT dbo.[replace ]] 名] VALUES (1)"); c.rollback();
				writer.executeUpdate("INSERT dbo.[replace ]] 名] VALUES (2)");
				for (var sql:provider.lockSql(dialect,tables)) s.execute(sql);
				s.executeUpdate("DELETE dbo.[replace ]] 名]");
				s.executeUpdate("INSERT dbo.[replace ]] 名] VALUES (3)"); c.rollback();
				try (var rows=s.executeQuery("SELECT id FROM dbo.[replace ]] 名]")) {assertTrue(rows.next());assertEquals(2,rows.getInt(1));} c.commit();
				for (var sql:provider.lockSql(dialect,tables)) s.execute(sql);
				s.executeUpdate("DELETE dbo.[replace ]] 名]"); s.executeUpdate("INSERT dbo.[replace ]] 名] VALUES (3)"); c.commit();
				c.setAutoCommit(true);
				s.execute("CREATE TRIGGER dbo.side_effect ON dbo.[replace ]] 名] AFTER INSERT AS PRINT 'side effect'");
				assertThrows(IllegalArgumentException.class,()->provider.validateTables(c,tables));
				s.execute("DROP TRIGGER dbo.side_effect");
				s.execute("CREATE FUNCTION dbo.visible_row(@id int) RETURNS TABLE WITH SCHEMABINDING AS RETURN SELECT 1 AS allowed WHERE @id>0");
				s.execute("CREATE SECURITY POLICY dbo.row_policy ADD FILTER PREDICATE dbo.visible_row(id) ON dbo.[replace ]] 名] WITH (STATE=ON)");
				assertThrows(IllegalArgumentException.class,()->provider.validateTables(c,tables));
				s.execute("DROP SECURITY POLICY dbo.row_policy");
				s.execute("CREATE TABLE dbo.temporal (id int PRIMARY KEY, start_at datetime2 GENERATED ALWAYS AS ROW START, end_at datetime2 GENERATED ALWAYS AS ROW END, PERIOD FOR SYSTEM_TIME(start_at,end_at)) WITH (SYSTEM_VERSIONING=ON)");
				assertThrows(IllegalArgumentException.class,()->provider.validateTables(c,List.of(new Table("temporal").setSchemaName("dbo"))));
				s.execute("CREATE VIEW dbo.indexed_view WITH SCHEMABINDING AS SELECT id FROM dbo.[replace ]] 名]");
				s.execute("CREATE UNIQUE CLUSTERED INDEX view_index ON dbo.indexed_view(id)");
				assertThrows(IllegalArgumentException.class,()->provider.validateTables(c,tables));
				s.execute("DROP VIEW dbo.indexed_view");
				s.execute("CREATE TABLE dbo.computed (id int, derived AS id+1)");
				assertThrows(IllegalArgumentException.class,()->provider.validateTables(c,List.of(new Table("computed").setSchemaName("dbo"))));
				s.execute("CREATE USER limited WITHOUT LOGIN"); s.execute("EXECUTE AS USER='limited'");
				try {assertThrows(SQLException.class,()->provider.validate(c));} finally {s.execute("REVERT");}
				s.execute("CREATE DATABASE SQLAPP_REPLACE_SOURCE");
				s.execute("CREATE DATABASE SQLAPP_REPLACE_TARGET");
				for (String mode:List.of("JDBC_BATCH", "NATIVE")) for (boolean reject:List.of(false,true))
					transfer(db,mode,reject);
			}
		}
	}

	private void copyNewerRows(MSSQLServerContainer db, String child, Map<String,javax.sql.DataSource> bindings) throws Exception {
		try (var from=connect(db,"SQLAPP_REPLACE_SOURCE"); var s=from.createStatement()) {
			s.execute("INSERT dbo."+child+" VALUES (2,1,'new')");
		}
		var job=Files.writeString(directory.resolve(child+"_newer.yaml"),"formatVersion: 1\nsource: from\ntarget: to\nsourceSchema: dbo\ntargetSchema: dbo\ntables: ["+child+"]\nschemaMode: CREATE_MISSING\ntargetPreparation: INCREMENTAL\ncreateForeignKeys: false\nincremental:\n  "+child+": {cursor: id}\n");
		var service=new TransferJobExecutionService();
		var result=service.execute(service.review(job,bindings,directory),bindings);
		assertEquals(TransferStagedReplacement.State.COMMITTED,result.staging().state());
		try (var c=connect(db,"SQLAPP_REPLACE_TARGET"); var s=c.createStatement(); var rows=s.executeQuery("SELECT COUNT(*) FROM dbo."+child)) {
			assertTrue(rows.next()); assertEquals(2,rows.getInt(1));
		}
	}

	private Connection connect(MSSQLServerContainer db, String catalog) throws SQLException {
		var connection=db.createConnection(""); connection.setCatalog(catalog); return connection;
	}
	private void transfer(MSSQLServerContainer db, String mode, boolean reject) throws Exception {
		String parent="p_"+mode+reject, child="c_"+mode+reject;
		try (var from=connect(db,"SQLAPP_REPLACE_SOURCE"); var to=connect(db,"SQLAPP_REPLACE_TARGET")) {
			for (var connection:List.of(from,to)) try (var s=connection.createStatement()) {
				s.execute("CREATE TABLE dbo."+parent+" (id int NOT NULL PRIMARY KEY, txt varchar(20))");
				s.execute("CREATE TABLE dbo."+child+" (id int NOT NULL PRIMARY KEY, parent_id int REFERENCES dbo."+parent+"(id), txt varchar(20)"+(connection==to && reject?", CHECK(txt<>'bad')":"")+")");
				s.execute("INSERT dbo."+parent+" VALUES ("+(connection==from?1:99)+",'value')");
				s.execute("INSERT dbo."+child+" VALUES (1,"+(connection==from?1:99)+",'"+(connection==from?"bad":"old")+"')");
			}
		}
		var bindings=Map.of("from",RowPurgeDockerScenarios.dataSource(()->connect(db,"SQLAPP_REPLACE_SOURCE")),
				"to",RowPurgeDockerScenarios.dataSource(()->connect(db,"SQLAPP_REPLACE_TARGET")));
		var job=Files.writeString(directory.resolve(parent+".yaml"),"formatVersion: 1\nsource: from\ntarget: to\nsourceSchema: dbo\ntargetSchema: dbo\ntables: ["+child+", "+parent+"]\nschemaMode: CREATE_MISSING\nchunkSize: 1\ntargetPreparation: STAGED_REPLACE\ninsertMethod: "+mode+"\n");
		var service=new TransferJobExecutionService();
		var review=service.review(job,bindings,directory);
		if (reject) {
			var failure=assertThrows(TransferJobExecutionService.ExecutionException.class,()->service.execute(review,bindings));
			assertEquals(TransferStagedReplacement.State.ROLLED_BACK,failure.outcome().staging().state());
		} else {
			var result=service.execute(review,bindings);
			assertEquals(TransferStagedReplacement.State.COMMITTED,result.staging().state());
			assertTrue(result.verificationResult().isMatch());
			copyNewerRows(db,child,bindings);
		}
		try (var c=connect(db,"SQLAPP_REPLACE_TARGET"); var s=c.createStatement()) {
			try (var rows=s.executeQuery("SELECT id FROM dbo."+parent)) {assertTrue(rows.next()); assertEquals(reject?99:1,rows.getInt(1));}
			try (var rows=s.executeQuery("SELECT parent_id FROM dbo."+child)) {assertTrue(rows.next()); assertEquals(reject?99:1,rows.getInt(1));}
		}
	}
}
