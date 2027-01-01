/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.sql.Connection;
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
import dev.sqlapp.data.schemas.User;

/** User lifecycle on owned disposable instances only. */
class SqlServerUserDockerTest {
	private static final String NAME = "app].名", MAPPED = "mapped].名", LOGIN = "login].名", SCHEMA = "sales].名";
	private static String q(String name) { return "[" + name.replace("]", "]]") + "]"; }
	private static String sql(Dialect dialect, User user, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSqlRequired(user, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void preservesUserKindMappingAndDefaultSchemaAndRequiresPermission(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_USERS"); s.execute("USE SQLAPP_USERS");
				s.execute("CREATE SCHEMA " + q(SCHEMA));
				s.execute("CREATE LOGIN " + q(LOGIN) + " WITH PASSWORD = '" + db.getPassword().replace("'", "''") + "'");
				var dialect = DialectResolver.getInstance().getDialect(c);
				var user = new User(NAME).setDefaultSchemaName(SCHEMA);
				var mapped = new User(MAPPED).setLoginUserName(LOGIN).setDefaultSchemaName(SCHEMA);
				s.execute(sql(dialect, user, SqlType.CREATE)); s.execute(sql(dialect, mapped, SqlType.CREATE));
				for (int i=0; i<20; i++) s.execute("CREATE USER [bulk_" + i + "] WITHOUT LOGIN");
				var count = new AtomicInteger();
				var counted = CountingJdbc.wrap(c, text -> text.contains("FROM sys.database_principals dp"), count);
				var reader = dialect.getCatalogReader().getUserReader();
				reader.setCatalogName(c.getCatalog());
				var users = reader.getAll(counted); assertEquals(1, count.get());
				user = users.stream().filter(u -> NAME.equals(u.getName())).findFirst().orElseThrow();
				mapped = users.stream().filter(u -> MAPPED.equals(u.getName())).findFirst().orElseThrow();
				assertEquals("NONE", user.getSpecifics().get("authentication_type"));
				assertNull(user.getLoginUserName()); assertEquals(SCHEMA, user.getDefaultSchemaName());
				assertEquals("INSTANCE", mapped.getSpecifics().get("authentication_type"));
				assertEquals(LOGIN, mapped.getLoginUserName());
				var catalog = new Catalog(c.getCatalog()); catalog.getUsers().add(user); catalog.getUsers().add(mapped);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				for (var restoredUser : restored.getUsers()) {
					s.execute(sql(dialect, restoredUser, SqlType.DROP));
					s.execute(sql(dialect, restoredUser, SqlType.CREATE));
				}
				try (var p = c.prepareStatement("SELECT authentication_type_desc,default_schema_name,CASE WHEN sid=SUSER_SID(?) THEN 1 ELSE 0 END FROM sys.database_principals WHERE name=?")) {
					p.setString(1, LOGIN); p.setString(2, MAPPED);
					try (var rows=p.executeQuery()) {
						assertTrue(rows.next()); assertEquals("INSTANCE", rows.getString(1));
						assertEquals(SCHEMA, rows.getString(2)); assertEquals(1, rows.getInt(3));
					}
				}
				// Ownership errors are preserved; no implicit transfer or cascade.
				s.execute("CREATE SCHEMA owned AUTHORIZATION " + q(NAME));
				final var owned = user;
				assertThrows(SQLException.class, () -> s.execute(sql(dialect, owned, SqlType.DROP)));
				s.execute("ALTER AUTHORIZATION ON SCHEMA::owned TO dbo");
				s.execute("CREATE USER limited WITHOUT LOGIN");
				var probe = new User("probe");
				s.execute("EXECUTE AS USER='limited'");
				try { assertThrows(SQLException.class, () -> s.execute(sql(dialect, probe, SqlType.CREATE))); }
				finally { s.execute("REVERT"); }
				s.execute("GRANT ALTER ANY USER TO limited");
				s.execute("EXECUTE AS USER='limited'");
				try {
					s.execute(sql(dialect, probe, SqlType.CREATE)); s.execute(sql(dialect, probe, SqlType.DROP));
					var hidden = reader.getAll(c).stream().filter(u -> MAPPED.equals(u.getName())).findFirst().orElseThrow();
					assertNull(hidden.getLoginUserName());
					assertThrows(IllegalArgumentException.class, () -> sql(dialect, hidden, SqlType.CREATE));
				} finally { s.execute("REVERT"); }
				// A genuinely orphaned INSTANCE user must not become WITHOUT LOGIN.
				s.execute("DROP LOGIN " + q(LOGIN));
				var orphan = reader.getAll(c).stream().filter(u -> MAPPED.equals(u.getName())).findFirst().orElseThrow();
				assertEquals("INSTANCE", orphan.getSpecifics().get("authentication_type"));
				assertNull(orphan.getLoginUserName());
				assertThrows(IllegalArgumentException.class, () -> sql(dialect, orphan, SqlType.CREATE));
				c.setAutoCommit(false);
				s.execute(sql(dialect, user, SqlType.DROP)); c.rollback(); c.setAutoCommit(true);
				assertTrue(reader.getAll(c).stream().anyMatch(u -> NAME.equals(u.getName())));
				System.out.println("SQL Server users: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}
}
