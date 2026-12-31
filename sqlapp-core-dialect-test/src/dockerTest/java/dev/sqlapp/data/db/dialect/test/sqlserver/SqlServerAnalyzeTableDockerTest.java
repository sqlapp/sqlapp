package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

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
