/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableSpace;

/** Empty filegroups on owned disposable instances only; no external file paths. */
class SqlServerTableSpaceDockerTest {
	private static final String DATABASE = "SQLAPP_GROUPS", NAME = "archive].名";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String sql(Dialect dialect, TableSpace space, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSqlRequired(space, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void emptyLifecycleMetadataBatchAndPermissionBoundaries(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE " + q(DATABASE)); s.execute("USE " + q(DATABASE));
				var dialect = DialectResolver.getInstance().getDialect(c);
				var requested = new TableSpace(NAME).setCatalogName(DATABASE);
				s.execute(sql(dialect, requested, SqlType.CREATE));
				for (int i=0; i<20; i++) s.execute("ALTER DATABASE " + q(DATABASE) + " ADD FILEGROUP [bulk_" + i + "]");
				var count = new AtomicInteger();
				var counted = CountingJdbc.wrap(c, text -> text.contains("FROM sys.filegroups f") || text.contains("FROM sys.database_files df"), count);
				var reader = dialect.getCatalogReader().getTableSpaceReader(); reader.setCatalogName(DATABASE);
				var groups = reader.getAllFull(counted); assertEquals(2, count.get());
				assertEquals(22, groups.size());
				var primary = groups.stream().filter(g -> "PRIMARY".equals(g.getName())).findFirst().orElseThrow();
				assertTrue(primary.isDefault()); assertEquals(Boolean.FALSE, primary.getReadOnly());
				assertEquals("true", primary.getSpecifics().get("has_files"));
				assertFalse(primary.getTableSpaceFiles().isEmpty());
				var empty = groups.stream().filter(g -> NAME.equals(g.getName())).findFirst().orElseThrow();
				assertFalse(empty.isDefault()); assertEquals(Boolean.FALSE, empty.getReadOnly());
				assertEquals("false", empty.getSpecifics().get("has_files")); assertTrue(empty.getTableSpaceFiles().isEmpty());
				var catalog = new Catalog(DATABASE); catalog.getTableSpaces().add(empty);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				var replay = restored.getTableSpaces().getFirst();
				s.execute(sql(dialect, replay, SqlType.DROP)); s.execute(sql(dialect, replay, SqlType.CREATE));
				// Reader reuse preserves the explicit filter and still uses two queries.
				reader.setObjectName(NAME); count.set(0);
				assertEquals(1, reader.getAllFull(counted).size()); assertEquals(2, count.get());
				assertThrows(SQLException.class, () -> s.execute("ALTER DATABASE " + q(DATABASE)
						+ " MODIFY FILEGROUP " + q(NAME) + " READ_ONLY"));
				// A file fixture exists only inside this owned disposable container.
				s.execute("ALTER DATABASE " + q(DATABASE) + " ADD FILEGROUP [state_group]");
				s.execute("ALTER DATABASE " + q(DATABASE) + " ADD FILE (NAME=N'state_file', "
						+ "FILENAME=N'/var/opt/mssql/data/sqlapp_fg_state.ndf', SIZE=5MB) TO FILEGROUP [state_group]");
				s.execute("ALTER DATABASE " + q(DATABASE) + " MODIFY FILEGROUP [state_group] READ_ONLY");
				reader.setObjectName("state_group");
				var readOnly = reader.getAll(c).getFirst();
				assertEquals(Boolean.TRUE, readOnly.getReadOnly());
				assertEquals("true", readOnly.getSpecifics().get("has_files"));
				assertThrows(IllegalArgumentException.class, () -> sql(dialect, readOnly, SqlType.CREATE));
				s.execute("ALTER DATABASE " + q(DATABASE) + " MODIFY FILEGROUP [state_group] READ_WRITE");
				s.execute("ALTER DATABASE " + q(DATABASE) + " MODIFY FILEGROUP [state_group] DEFAULT");
				assertTrue(reader.getAll(c).getFirst().isDefault());
				s.execute("ALTER DATABASE " + q(DATABASE) + " MODIFY FILEGROUP [PRIMARY] DEFAULT");
				var stale = new TableSpace("state_group").setCatalogName(DATABASE);
				assertThrows(SQLException.class, () -> s.execute(sql(dialect, stale, SqlType.DROP)));
				reader.setObjectName(NAME);
				s.execute("CREATE USER limited WITHOUT LOGIN");
				s.execute("EXECUTE AS USER='limited'");
				var probe = new TableSpace("probe").setCatalogName(DATABASE);
				try { assertThrows(SQLException.class, () -> s.execute(sql(dialect, probe, SqlType.CREATE))); }
				finally { s.execute("REVERT"); }
				s.execute("GRANT ALTER ON DATABASE::" + q(DATABASE) + " TO limited");
				s.execute("EXECUTE AS USER='limited'");
				try { s.execute(sql(dialect, probe, SqlType.CREATE)); s.execute(sql(dialect, probe, SqlType.DROP)); }
				finally { s.execute("REVERT"); }
				// Native state is authoritative if the model became stale.
				s.execute("BEGIN TRANSACTION");
				try { assertThrows(SQLException.class, () -> s.execute(sql(dialect, requested, SqlType.DROP))); }
				finally { s.execute("ROLLBACK"); }
				s.execute(sql(dialect, requested, SqlType.DROP));
				assertTrue(reader.getAll(c).isEmpty()); assertTrue(c.getAutoCommit());
				System.out.println("SQL Server filegroups: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}
}
