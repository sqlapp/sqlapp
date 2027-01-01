/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.sql.SQLException;
import java.util.List;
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
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Type;

class SqlServerTableTypeDockerTest {
	private static final String SCHEMA = "sales].名", NAME = "batch].名";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String sql(Dialect dialect, Type type, SqlType operation) {
		return dialect.createSqlFactoryRegistry().createSqlRequired(type, operation).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void roundTripsBasicTypeAndRejectsUnmodeledFeatures(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_TABLE_TYPES"); s.execute("USE SQLAPP_TABLE_TYPES");
				s.execute("CREATE SCHEMA " + q(SCHEMA));
				String qualified = q(SCHEMA) + "." + q(NAME);
				s.execute("CREATE TYPE " + qualified + " AS TABLE (z nvarchar(16) NULL, a decimal(35,9) NOT NULL DEFAULT 12.25, "
						+ "moment datetime2(0) NULL, id int IDENTITY(17,3) NOT NULL, "
						+ "ratio float(53) NULL DEFAULT 1.23456789012345, memo nvarchar(max) NULL)");
				s.execute("CREATE TYPE " + q(SCHEMA) + ".[indexed] AS TABLE (id int PRIMARY KEY)");
				s.execute("CREATE TYPE " + q(SCHEMA) + ".[checked] AS TABLE (id int CHECK(id>0))");
				for (int i=0; i<12; i++) s.execute("CREATE TYPE " + q(SCHEMA) + ".[bulk_" + i + "] AS TABLE (v int NULL)");
				var dialect = DialectResolver.getInstance().getDialect(c);
				var reader = dialect.getCatalogReader().getSchemaReader().getTypeReader();
				reader.setCatalogName(c.getCatalog()); reader.setSchemaName(SCHEMA);
				var count = new AtomicInteger();
				var counted = CountingJdbc.wrap(c, text -> text.contains("FROM sys.table_types t"), count);
				var types = reader.getAllFull(counted); assertEquals(15, types.size()); assertEquals(2, count.get());
				var type = types.stream().filter(t -> NAME.equals(t.getName())).findFirst().orElseThrow();
				assertEquals(List.of("z", "a", "moment", "id", "ratio", "memo"), type.getColumns().stream().map(col -> col.getName()).toList());
				assertFalse(type.getColumns().get("z").isNotNull()); assertEquals(16L, type.getColumns().get("z").getLength());
				assertEquals(32L, type.getColumns().get("z").getOctetLength());
				assertEquals(35L, type.getColumns().get("a").getLength()); assertEquals(9, type.getColumns().get("a").getScale());
				assertTrue(type.getColumns().get("a").isNotNull());
				assertEquals(0L, type.getColumns().get("moment").getLength());
				assertEquals(17L, type.getColumns().get("id").getIdentityStartValue());
				assertEquals(3L, type.getColumns().get("id").getIdentityStep());
				for (String name : List.of("indexed", "checked")) {
					var unsupported = types.stream().filter(t -> name.equals(t.getName())).findFirst().orElseThrow();
					assertThrows(IllegalArgumentException.class, () -> sql(dialect, unsupported, SqlType.CREATE));
				}
				final Type restored = SchemaUtils.readXml(new StringReader(type.asXml()));
				s.execute(sql(dialect, restored, SqlType.DROP)); s.execute(sql(dialect, restored, SqlType.CREATE));
				try (var rows = s.executeQuery("DECLARE @v " + qualified + "; INSERT @v(z,memo) VALUES(N'日本語',REPLICATE(CAST(N'文' AS nvarchar(max)),5000)); SELECT id,z,a,ratio,LEN(memo) FROM @v")) {
					assertTrue(rows.next()); assertEquals(17, rows.getInt(1)); assertEquals("日本語", rows.getString(2));
					assertEquals(0, new java.math.BigDecimal("12.25").compareTo(rows.getBigDecimal(3)));
					assertEquals(1.23456789012345, rows.getDouble(4), 1e-14); assertEquals(5000, rows.getInt(5));
				}
				s.execute("CREATE USER limited WITHOUT LOGIN");
				s.execute("EXECUTE AS USER='limited'");
				var probe = restored.clone().setName("probe");
				try { assertThrows(SQLException.class, () -> s.execute(sql(dialect, probe, SqlType.CREATE))); }
				finally { s.execute("REVERT"); }
				s.execute("GRANT CREATE TYPE TO limited"); s.execute("GRANT ALTER ON SCHEMA::" + q(SCHEMA) + " TO limited");
				s.execute("EXECUTE AS USER='limited'");
				try { s.execute(sql(dialect, probe, SqlType.CREATE)); s.execute(sql(dialect, probe, SqlType.DROP)); }
				finally { s.execute("REVERT"); }
				s.execute("CREATE PROCEDURE dbo.dependency @v " + qualified + " READONLY AS SELECT COUNT(*) FROM @v");
				assertThrows(SQLException.class, () -> s.execute(sql(dialect, restored, SqlType.DROP)));
				s.execute("DROP PROCEDURE dbo.dependency");
				c.setAutoCommit(false); s.execute(sql(dialect, restored, SqlType.DROP)); c.rollback(); c.setAutoCommit(true);
				reader.setObjectName(NAME); count.set(0);
				assertEquals(1, reader.getAllFull(counted).size()); assertEquals(2, count.get());
				System.out.println("SQL Server table types: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}
}
