package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory.Sampling;

/** Exercises generated SQL only against owned disposable servers. */
class SqlServerAnalyzeTableDockerTest {
	private static final String SCHEMA = "stats].schema";
	private static final String NAME = "table].名";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String target() { return q(SCHEMA) + "." + q(NAME); }

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest", "2025-latest-cs"})
	void updatesAllExistingStatisticsAndRequiresAlter(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version.replace("-cs", ""))
				.acceptLicense().withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_STATS" + (version.endsWith("-cs") ? " COLLATE Latin1_General_100_CS_AS" : ""));
				s.execute("ALTER DATABASE SQLAPP_STATS SET AUTO_UPDATE_STATISTICS OFF");
				s.execute("USE SQLAPP_STATS");
				s.execute("CREATE SCHEMA " + q(SCHEMA));
				s.execute("CREATE TABLE " + target() + "(id int, value int)");
				s.execute("INSERT " + target() + " VALUES(1,2),(2,3),(3,4)");
				s.execute("CREATE INDEX ix ON " + target() + "(id)");
				s.execute("CREATE STATISTICS " + q("stats].名") + " ON " + target() + "(value) WITH FULLSCAN");
				// Same name in another schema proves that generation honors the schema.
				s.execute("CREATE TABLE dbo." + q(NAME) + "(id int)");
				s.execute("INSERT dbo." + q(NAME) + " VALUES(1)");
				s.execute("CREATE INDEX other_ix ON dbo." + q(NAME) + "(id)");
				s.execute("INSERT dbo." + q(NAME) + " VALUES(2)");
				s.execute("INSERT " + target() + " VALUES(4,5),(5,6)");
				assertStatistics(c, SCHEMA, 3, 2);
				final var table = new Table(NAME).setSchemaName(SCHEMA);
				final var before = table.asXml();
				final var registry = DialectResolver.getInstance().getDialect(c).createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				final var operations = registry.createSqlRequired(table, SqlType.ANALYZE);
				assertEquals(1, operations.size());
				final String sql = operations.getFirst().getSqlText();
				s.execute(sql);
				assertStatistics(c, SCHEMA, 5, 0);
				assertStatistics(c, "dbo", 1, 1);
				assertEquals(before, table.asXml());
				s.execute("CREATE USER stats_limited WITHOUT LOGIN");
				s.execute("GRANT SELECT ON OBJECT::" + target() + " TO stats_limited");
				s.execute("EXECUTE AS USER='stats_limited'");
				try { assertThrows(SQLException.class, () -> s.execute(sql)); }
				finally { s.execute("REVERT"); }
				s.execute("INSERT " + target() + " VALUES(6,7)");
				s.execute("GRANT ALTER ON OBJECT::" + target() + " TO stats_limited");
				s.execute("EXECUTE AS USER='stats_limited'");
				try { s.execute(sql); }
				finally { s.execute("REVERT"); }
				assertStatistics(c, SCHEMA, 6, 0);
				assertTrue(c.getAutoCommit());
				assertEquals("SQLAPP_STATS", c.getCatalog());
				System.out.println("SQL Server statistics: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest", "2025-latest-cs"})
	void selectsStatisticsAndHonorsSampling(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version.replace("-cs", ""))
				.acceptLicense().withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_SAMPLING" + (version.endsWith("-cs") ? " COLLATE Latin1_General_100_CS_AS" : ""));
				s.execute("ALTER DATABASE SQLAPP_SAMPLING SET AUTO_UPDATE_STATISTICS OFF");
				s.execute("USE SQLAPP_SAMPLING"); s.execute("CREATE SCHEMA " + q(SCHEMA));
				s.execute("CREATE TABLE " + target() + "(id int, value int, padding char(400))");
				s.execute("INSERT " + target() + " SELECT TOP(50000) ROW_NUMBER() OVER(ORDER BY (SELECT NULL)), "
						+ "ROW_NUMBER() OVER(ORDER BY (SELECT NULL)),REPLICATE('x',400) FROM sys.all_objects a CROSS JOIN sys.all_objects b");
				s.execute("CREATE INDEX ix ON " + target() + "(id)");
				final String stat = "stats].名";
				s.execute("CREATE STATISTICS " + q(stat) + " ON " + target() + "(value) WITH FULLSCAN");
				s.execute("INSERT " + target() + " SELECT TOP(100) 60000,1,REPLICATE('x',400) FROM sys.all_objects");
				final var table = new Table(NAME).setSchemaName(SCHEMA);
				final var registry = DialectResolver.getInstance().getDialect(c).createSqlFactoryRegistry();
				final var factory = (SqlServerAnalyzeTableFactory) registry.getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);
				factory.setStatisticsNames(List.of(stat)); factory.setSampling(Sampling.fullScan());
				execute(c, factory, table);
				assertEquals(new Statistics(50100, 50100, 0), statistics(c, stat));
				assertEquals(new Statistics(50000, 50000, 100), statistics(c, "ix"));
				factory.setStatisticsNames(List.of(stat, "ix")); execute(c, factory, table);
				assertEquals(new Statistics(50100, 50100, 0), statistics(c, "ix"));
				factory.setStatisticsNames(List.of(stat));
				factory.setSampling(Sampling.percent(20)); execute(c, factory, table);
				final var percent = statistics(c, stat); assertSample(percent, "PERCENT");
				factory.setSampling(Sampling.rows(5000)); execute(c, factory, table);
				final var rows = statistics(c, stat); assertSample(rows, "ROWS");
				factory.setSampling(Sampling.fullScan()); execute(c, factory, table);
				s.execute("INSERT " + target() + " VALUES(70000,7,'y')");
				factory.setSampling(Sampling.resample()); execute(c, factory, table);
				assertEquals(new Statistics(50101, 50101, 0), statistics(c, stat));
				// No selected names means all existing statistics; keep explicit sampling.
				factory.setStatisticsNames(List.of()); factory.setSampling(Sampling.fullScan()); execute(c, factory, table);
				assertEquals(new Statistics(50101, 50101, 0), statistics(c, "ix"));
				factory.setStatisticsNames(List.of("missing].名"));
				assertThrows(SQLException.class, () -> execute(c, factory, table));
				System.out.println("SQL Server sampling: " + c.getMetaData().getDatabaseProductVersion() + "; " + version
						+ "; percent rows_sampled=" + percent.sampled() + "; ROWS rows_sampled=" + rows.sampled());
			}
		}
	}

	private static void execute(Connection c, SqlServerAnalyzeTableFactory factory, Table table) throws SQLException {
		try (var s = c.createStatement()) {
			for (var operation : factory.createSql(table)) { s.execute(operation.getSqlText()); }
		}
	}

	private record Statistics(long rows, long sampled, long changes) { }
	private static void assertSample(Statistics stats, String mode) {
		assertEquals(50100, stats.rows()); assertEquals(0, stats.changes());
		assertTrue(stats.sampled() > 0 && stats.sampled() < stats.rows(), mode + ": " + stats);
	}

	private static Statistics statistics(Connection c, String name) throws SQLException {
		try (var p = c.prepareStatement("SELECT p.rows,p.rows_sampled,p.modification_counter FROM sys.stats s "
				+ "CROSS APPLY sys.dm_db_stats_properties(s.object_id,s.stats_id) p "
				+ "JOIN sys.objects o ON o.object_id=s.object_id JOIN sys.schemas ns ON ns.schema_id=o.schema_id "
				+ "WHERE ns.name=? AND o.name=? AND s.name=?")) {
			p.setNString(1, SCHEMA); p.setNString(2, NAME); p.setNString(3, name);
			try (var rs = p.executeQuery()) {
				assertTrue(rs.next(), name); final var result = new Statistics(rs.getLong(1), rs.getLong(2), rs.getLong(3));
				assertFalse(rs.next()); return result;
			}
		}
	}

	private static void assertStatistics(Connection c, String schema, long rows, long changes) throws SQLException {
		try (var p = c.prepareStatement("SELECT p.rows,p.modification_counter FROM sys.stats s "
				+ "CROSS APPLY sys.dm_db_stats_properties(s.object_id,s.stats_id) p "
				+ "JOIN sys.objects o ON o.object_id=s.object_id JOIN sys.schemas ns ON ns.schema_id=o.schema_id "
				+ "WHERE ns.name=? AND o.name=?")) {
			p.setNString(1, schema); p.setNString(2, NAME);
			try (var rs = p.executeQuery()) {
				int count = 0;
				while (rs.next()) { assertEquals(rows, rs.getLong(1)); assertEquals(changes, rs.getLong(2)); count++; }
				assertEquals(schema.equals(SCHEMA) ? 2 : 1, count);
			}
		}
	}
}
