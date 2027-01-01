/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Generated maintenance SQL against owned, disposable servers only. */
class SqlServerOptimizeTableDockerTest {
	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void reorganizesIndexesAndPropagatesServerRestrictions(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_OPTIMIZE");
				s.execute("USE SQLAPP_OPTIMIZE");
				s.execute("CREATE SCHEMA [sales]].schema]");
				String target = "[sales]].schema].[items]].名]";
				s.execute("CREATE TABLE " + target + "(id int NOT NULL PRIMARY KEY, value int, payload varchar(max))");
				s.execute("INSERT " + target + " VALUES(1,2,REPLICATE('x',1000)),(2,3,'y')");
				s.execute("CREATE INDEX [ix]].名] ON " + target + "(value)");
				final var table = new Table("items].名").setSchemaName("sales].schema");
				final var registry = DialectResolver.getInstance().getDialect(c).createSqlFactoryRegistry();
				final var factory = (SqlServerOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
				final String all = factory.createSql(table).getFirst().getSqlText();
				s.execute(all);
				factory.setIndexNames(List.of("ix].名"));
				for (Boolean option : new Boolean[] {null, false, true}) {
					factory.setLobCompaction(option);
					s.execute(factory.createSql(table).getFirst().getSqlText());
				}
				factory.setLobCompaction(null);
				final String selected = factory.createSql(table).getFirst().getSqlText();
				s.execute("CREATE USER optimize_limited WITHOUT LOGIN");
				s.execute("GRANT SELECT ON OBJECT::" + target + " TO optimize_limited");
				s.execute("EXECUTE AS USER='optimize_limited'");
				try { assertThrows(SQLException.class, () -> s.execute(selected)); }
				finally { s.execute("REVERT"); }
				s.execute("GRANT ALTER ON OBJECT::" + target + " TO optimize_limited");
				s.execute("EXECUTE AS USER='optimize_limited'");
				try { s.execute(selected); }
				finally { s.execute("REVERT"); }
				s.execute("ALTER INDEX [ix]].名] ON " + target + " SET (ALLOW_PAGE_LOCKS = OFF)");
				assertThrows(SQLException.class, () -> s.execute(selected));
				assertThrows(SQLException.class, () -> s.execute(all));
				s.execute("ALTER INDEX [ix]].名] ON " + target + " SET (ALLOW_PAGE_LOCKS = ON)");
				s.execute("ALTER INDEX [ix]].名] ON " + target + " DISABLE");
				assertThrows(SQLException.class, () -> s.execute(selected));
				factory.setIndexNames(List.of("missing"));
				assertThrows(SQLException.class, () -> s.execute(factory.createSql(table).getFirst().getSqlText()));
				try (var rows = s.executeQuery("SELECT COUNT(*),SUM(id),SUM(value) FROM " + target)) {
					assertTrue(rows.next()); assertEquals(2, rows.getInt(1));
					assertEquals(3, rows.getInt(2)); assertEquals(5, rows.getInt(3));
				}
				assertTrue(c.getAutoCommit());
				System.out.println("SQL Server optimize: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}
}
