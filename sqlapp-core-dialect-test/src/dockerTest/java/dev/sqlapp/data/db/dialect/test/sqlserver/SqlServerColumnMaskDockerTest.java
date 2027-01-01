/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

/** End-to-end masks using owned disposable servers, never an external database. */
class SqlServerColumnMaskDockerTest {
	private static final String SCHEMA = "sales].schema", TABLE = "items].名", COLUMN = "email].名";
	private static final String VALUE = "alice@example.org";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String target() { return q(SCHEMA) + "." + q(TABLE); }

	private static Table table(String mask) {
		var table = new Table(TABLE).setSchemaName(SCHEMA);
		table.getColumns().add(new Column(COLUMN).setDataType(DataType.NVARCHAR).setLength(60).setMaskingFunction(mask));
		return table;
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void masksMetadataAndXmlReplayPreserveDataAndPermissionBoundaries(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_MASKS"); s.execute("USE SQLAPP_MASKS");
				s.execute("CREATE SCHEMA " + q(SCHEMA));
				final var dialect = DialectResolver.getInstance().getDialect(c);
				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setForceQuoteNames(true);
				s.execute(registry.createSqlRequired(table(null), SqlType.CREATE).getFirst().getSqlText());
				s.execute("INSERT " + target() + " VALUES(N'" + VALUE + "')");
				s.execute("CREATE USER mask_limited WITHOUT LOGIN");
				s.execute("GRANT SELECT, ALTER ON OBJECT::" + target() + " TO mask_limited");
				final var plain = table(null); final var masked = table("default()");
				s.execute("EXECUTE AS USER='mask_limited'");
				try { assertThrows(SQLException.class, () -> executeDiff(c, dialect, plain, masked)); }
				finally { s.execute("REVERT"); }
				s.execute("GRANT ALTER ANY MASK TO mask_limited");
				s.execute("EXECUTE AS USER='mask_limited'");
				try { executeDiff(c, dialect, plain, masked); assertEquals("xxxx", value(c, target())); }
				finally { s.execute("REVERT"); }
				assertEquals(VALUE, value(c, target()));
				assertEquals("default()", column(c, dialect).getMaskingFunction());
				final var changed = table("partial(1,\"秘'密\",1)");
				executeDiff(c, dialect, masked, changed);
				assertMasked(c, "a秘'密g");
				s.execute("GRANT UNMASK TO mask_limited");
				assertMasked(c, VALUE);
				s.execute("REVOKE UNMASK FROM mask_limited");
				final var read = column(c, dialect);
				assertTrue(read.getMaskingFunction().contains("秘'密"), read.getMaskingFunction());
				final var replay = new Table("replay").setSchemaName(SCHEMA);
				replay.getColumns().add(read);
				final Table restored = SchemaUtils.readXml(new StringReader(replay.asXml()));
				s.execute(registry.createSqlRequired(restored, SqlType.CREATE).getFirst().getSqlText());
				String replayTarget = q(SCHEMA) + ".[replay]";
				s.execute("INSERT " + replayTarget + " VALUES(N'" + VALUE + "')");
				s.execute("GRANT SELECT ON OBJECT::" + replayTarget + " TO mask_limited");
				s.execute("EXECUTE AS USER='mask_limited'");
				try { assertEquals("a秘'密g", value(c, replayTarget)); }
				finally { s.execute("REVERT"); }
				c.setAutoCommit(false);
				executeDiff(c, dialect, changed, plain); c.rollback(); c.setAutoCommit(true);
				assertMasked(c, "a秘'密g");
				executeDiff(c, dialect, changed, plain);
				assertNull(column(c, dialect).getMaskingFunction());
				assertMasked(c, VALUE); assertEquals(VALUE, value(c, target()));
				System.out.println("SQL Server masks: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}

	private static void executeDiff(Connection c, Dialect dialect, Table before, Table after) throws SQLException {
		final var registry = dialect.createSqlFactoryRegistry();
		try (var s = c.createStatement()) {
			for (var operation : registry.getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after)))
				s.execute(operation.getSqlText());
		}
	}

	private static Column column(Connection c, Dialect dialect) throws SQLException {
		final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader().getColumnReader();
		final var context = new dev.sqlapp.data.parameter.ParametersContext();
		context.put("catalogName", c.getCatalog()); context.put("schemaName", SCHEMA); context.put("tableName", TABLE);
		final var columns = reader.getAll(c, context); assertEquals(1, columns.size()); return columns.getFirst();
	}

	private static String value(Connection c, String target) throws SQLException {
		try (var s = c.createStatement(); var rows = s.executeQuery("SELECT " + q(COLUMN) + " FROM " + target)) {
			assertTrue(rows.next()); final String result = rows.getString(1); assertFalse(rows.next()); return result;
		}
	}

	private static void assertMasked(Connection c, String expected) throws SQLException {
		try (var s = c.createStatement()) {
			s.execute("EXECUTE AS USER='mask_limited'");
			try { assertEquals(expected, value(c, target())); } finally { s.execute("REVERT"); }
		}
	}
}
