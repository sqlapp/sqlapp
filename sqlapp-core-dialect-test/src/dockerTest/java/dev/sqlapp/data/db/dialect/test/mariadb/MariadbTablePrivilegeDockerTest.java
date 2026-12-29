/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Explicit privilege replay against owned, disposable local containers only. */
class MariadbTablePrivilegeDockerTest {
	private static final String DB = "other`app";
	private static final String TABLE = "select.table";
	private static final String TARGET = "`other``app`.`select.table`";
	private static final String USER = "`O'Reilly``reader`@`%`";
	private static final String LOCAL_USER = "`O'Reilly``reader`@`localhost`";

	@ParameterizedTest
	@ValueSource(strings = { "10.0", "10.1", "10.3", "10.5", "11.4", "11.8", "12.1" })
	void roundTripsExplicitTableViewAndColumnGrants(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version).withUrlParam("sslMode", "disable")
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				final boolean publicRole = connection.getMetaData().getDatabaseMajorVersion() >= 11;
				final boolean history = publicRole || connection.getMetaData().getDatabaseMinorVersion() >= 3;
				System.out.println("MariaDB table privilege verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("CREATE DATABASE `other``app`");
				statement.execute("CREATE TABLE " + TARGET + " (id INT, `c``1` INT)");
				statement.execute("CREATE VIEW `other``app`.`v``1` AS SELECT * FROM " + TARGET);
				statement.execute("CREATE USER " + USER);
				statement.execute("CREATE USER " + LOCAL_USER);
				statement.execute("CREATE USER ''@'%'");
				statement.execute("CREATE ROLE `reader``role`");
				statement.execute("GRANT SELECT, UPDATE, TRIGGER ON " + TARGET + " TO " + USER + " WITH GRANT OPTION");
				statement.execute("GRANT INSERT ON " + TARGET + " TO " + LOCAL_USER);
				statement.execute("GRANT SELECT (`c``1`), UPDATE (`c``1`) ON " + TARGET + " TO `reader``role` WITH GRANT OPTION");
				statement.execute("GRANT REFERENCES (id) ON " + TARGET + " TO " + LOCAL_USER);
				statement.execute("GRANT SELECT ON `other``app`.`v``1` TO `reader``role`");
				statement.execute("GRANT SHOW VIEW ON `other``app`.`v``1` TO " + LOCAL_USER);
				statement.execute("GRANT SELECT ON " + TARGET + " TO ''@'%'");
				if (publicRole)
					statement.execute("GRANT SELECT (`c``1`) ON " + TARGET + " TO PUBLIC");
				if (history) {
					statement.execute("CREATE TABLE `other``app`.history (id INT PRIMARY KEY) WITH SYSTEM VERSIONING");
					statement.execute("GRANT DELETE HISTORY ON `other``app`.history TO " + USER);
				}
				final var objects = objects(connection, dialect);
				final var columns = columns(connection, dialect);
				assertEquals(history ? 9 : 8, objects.size());
				assertEquals(publicRole ? 4 : 3, columns.size());
				assertEquals(1, objects.stream().filter(p -> p.getPrivilege().equals("GRANT OPTION")).count());
				assertEquals(2, columns.stream().filter(ColumnPrivilege::isGrantable).count());
				final var catalog = new Catalog();
				for (final var p : objects) catalog.getObjectPrivileges().add(p);
				for (final var p : columns) catalog.getColumnPrivileges().add(p);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				assertEquals(objectSnapshot(objects), objectSnapshot(restored.getObjectPrivileges()));
				assertEquals(columnSnapshot(columns), columnSnapshot(restored.getColumnPrivileges()));
				final var objectFilter = dialect.getCatalogReader().getObjectPrivilegeReader();
				objectFilter.setSchemaName(DB); objectFilter.setObjectName(TABLE);
				assertEquals(6, objectFilter.getAll(connection).size());
				objectFilter.setObjectName("missing' OR 1=1");
				assertTrue(objectFilter.getAll(connection).isEmpty());
				final var columnFilter = dialect.getCatalogReader().getColumnPrivilegeReader();
				columnFilter.setSchemaName(DB); columnFilter.setTableName(TABLE); columnFilter.setColumnName("c`1");
				assertEquals(publicRole ? 3 : 2, columnFilter.getAll(connection).size());
				columnFilter.setSchemaName("not-present");
				assertTrue(columnFilter.getAll(connection).isEmpty());
				final Map<String, ObjectPrivilege> options = new LinkedHashMap<>();
				for (final var p : objects)
					if (p.isGrantable() || p.getPrivilege().equals("GRANT OPTION"))
						options.put(p.getSchemaName()+"/"+p.getObjectName()+"/"+p.getGranteeName(), p);
				for (final var p : options.values())
					execute(statement, registry.createSqlRequired(p.clone().setPrivilege("GRANT OPTION").setGrantable(false), SqlType.REVOKE));
				for (final var p : columns) execute(statement, registry.createSqlRequired(p, SqlType.REVOKE));
				for (final var p : objects)
					if (!p.getPrivilege().equals("GRANT OPTION")) execute(statement, registry.createSqlRequired(p, SqlType.REVOKE));
				assertTrue(objects(connection, dialect).isEmpty());
				assertTrue(columns(connection, dialect).isEmpty());
				for (final var p : restored.getObjectPrivileges()) execute(statement, registry.createSqlRequired(p, SqlType.GRANT));
				for (final var p : restored.getColumnPrivileges()) execute(statement, registry.createSqlRequired(p, SqlType.GRANT));
				assertEquals(objectSnapshot(objects), objectSnapshot(objects(connection, dialect)));
				assertEquals(columnSnapshot(columns), columnSnapshot(columns(connection, dialect)));
				statement.execute("SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'");
				for (final var p : restored.getObjectPrivileges()) execute(statement, registry.createSqlRequired(p, SqlType.GRANT));
				for (final var p : restored.getColumnPrivileges()) execute(statement, registry.createSqlRequired(p, SqlType.GRANT));
				assertEquals(objectSnapshot(objects), objectSnapshot(objects(connection, dialect)));
				assertEquals(columnSnapshot(columns), columnSnapshot(columns(connection, dialect)));
				statement.execute("CREATE USER limited@'%' IDENTIFIED BY 'privilege-test-only'");
				try (var limited = connect(db, "limited", "privilege-test-only")) {
					assertThrows(RuntimeException.class, () -> objects(limited, dialect));
					assertThrows(RuntimeException.class, () -> columns(limited, dialect));
					statement.execute("GRANT SELECT (Host, User, Db, Table_name, Table_priv) ON mysql.tables_priv TO limited@'%'");
					statement.execute("GRANT SELECT (Host, User, Db, Table_name, Column_name, Column_priv) ON mysql.columns_priv TO limited@'%'");
					statement.execute("GRANT SELECT (Host, User, is_role) ON mysql.user TO limited@'%'");
					assertEquals(objectSnapshot(objects), objectSnapshot(objects(limited, dialect)));
					assertEquals(columnSnapshot(columns), columnSnapshot(columns(limited, dialect)));
					try (var denied = limited.createStatement()) {
						assertThrows(SQLException.class, () -> execute(denied, registry.createSqlRequired(objects.getFirst(), SqlType.GRANT)));
					}
				}
			}
		}
	}

	private static List<ObjectPrivilege> objects(final Connection connection, final Dialect dialect) {
		final var reader = dialect.getCatalogReader().getObjectPrivilegeReader(); reader.setSchemaName(DB);
		return reader.getAll(connection);
	}

	private static List<ColumnPrivilege> columns(final Connection connection, final Dialect dialect) {
		final var reader = dialect.getCatalogReader().getColumnPrivilegeReader(); reader.setSchemaName(DB);
		return reader.getAll(connection);
	}

	private static List<String> objectSnapshot(final List<ObjectPrivilege> values) {
		return values.stream().map(p -> p.getSchemaName()+"/"+p.getObjectName()+"/"+p.getGranteeName()+"/"+p.getPrivilege()+"/"
				+p.isGrantable()+"/"+p.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}

	private static List<String> columnSnapshot(final List<ColumnPrivilege> values) {
		return values.stream().map(p -> p.getSchemaName()+"/"+p.getObjectName()+"/"+p.getColumnName()+"/"+p.getGranteeName()+"/"
				+p.getPrivilege()+"/"+p.isGrantable()+"/"+p.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}

	private static void execute(final Statement statement, final List<SqlOperation> sql) throws SQLException {
		for (final var operation : sql) statement.execute(operation.getSqlText());
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource(); source.setUrl(db.getJdbcUrl().replace("/"+db.getDatabaseName(), "/"));
		source.setUser(user); source.setPassword(password); return source.getConnection();
	}
}
