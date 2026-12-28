/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

/** Real-engine checks of generated lifecycle DDL and the shared metadata model. */
class ConstraintLifecycleDockerTest {

	@Test
	void postgres18() throws Exception {
		try (var container = new PostgreSQLContainer("postgres:18.4")) {
			container.start();
			try (var connection = container.createConnection("")) {
				verifyUnvalidatedCheck(connection, "public");
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				Table checkSource = read(connection, "public", "lifecycle_items");
				Table checkTarget = checkSource.clone();
				checkTarget.getConstraints().get("ck_lifecycle").setEnforced(false).setValidated(null);
				alter(connection, checkSource, checkTarget);
				assertState(connection, "public", "lifecycle_items", "ck_lifecycle", false, false);
				statement(connection, "INSERT INTO lifecycle_items VALUES (-1)");
				checkSource = read(connection, "public", "lifecycle_items");
				checkTarget = checkSource.clone();
				checkTarget.getConstraints().get("ck_lifecycle").setEnforced(true).setValidated(false);
				alter(connection, checkSource, checkTarget);
				assertState(connection, "public", "lifecycle_items", "ck_lifecycle", true, false);
				verifyPostgresForeignKey(connection, dialect);
				Table table = table("named_nn", "public");
				table.getConstraints().add(new NotNullConstraint("nn_lifecycle", table.getColumns().get("id"))
						.setEnforced(true).setValidated(false).setNoInherit(true));
				var createNotNull = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
				assertEquals(2, createNotNull.size());
				execute(connection, createNotNull.subList(0, 1));
				statement(connection, "INSERT INTO named_nn VALUES (NULL)");
				execute(connection, createNotNull.subList(1, 2));
				assertState(connection, "public", "named_nn", "nn_lifecycle", true, false);
				Table source = read(connection, "public", "named_nn");
				assertTrue(((NotNullConstraint) source.getConstraints().get("nn_lifecycle")).isNoInherit());
				Table target = source.clone();
				target.getConstraints().get("nn_lifecycle").setValidated(true);
				assertThrows(SQLException.class, () -> alter(connection, source, target));
				statement(connection, "DELETE FROM named_nn");
				alter(connection, source, target);
				assertState(connection, "public", "named_nn", "nn_lifecycle", true, true);
				Domain domain = new Domain("positive_lifecycle").setSchemaName("public").setDataType(DataType.INT);
				domain.getChecks().add(new DomainCheckConstraint("ck_domain_lifecycle", "VALUE > 0")
						.setEnforced(true).setValidated(false));
				execute(connection, dialect.createSqlFactoryRegistry().createSql(domain, SqlType.CREATE));
				Domain validated = domain.clone();
				validated.getChecks().get("ck_domain_lifecycle").setValidated(true);
				execute(connection, dialect.createSqlFactoryRegistry().getSqlFactory(validated, SqlType.ALTER)
						.createDiffSql(domain.diff(validated)));
				try (var statement = connection.createStatement(); var result = statement.executeQuery(
						"SELECT convalidated FROM pg_constraint WHERE conname = 'ck_domain_lifecycle'")) {
					assertTrue(result.next());
					assertTrue(result.getBoolean(1));
				}
			}
		}
	}

	private void verifyPostgresForeignKey(Connection connection, Dialect dialect) throws Exception {
		Table parent = table("fk_parent", "public"), child = table("fk_child", "public");
		parent.getConstraints().add(new UniqueConstraint("pk_lifecycle", true, parent.getColumns().get("id")));
		var fk = child.getConstraints().addForeignKeyConstraint("fk_lifecycle", child.getColumns().get("id"),
				parent.getColumns().get("id"));
		fk.setEnforced(false).setValidated(false);
		var registry = dialect.createSqlFactoryRegistry();
		execute(connection, registry.createSql(parent, SqlType.CREATE));
		execute(connection, registry.createSql(child, SqlType.CREATE));
		assertState(connection, "public", "fk_child", "fk_lifecycle", false, false);
		statement(connection, "INSERT INTO fk_child VALUES (9)");
		Table source = read(connection, "public", "fk_child"), target = source.clone();
		target.getConstraints().get("fk_lifecycle").setEnforced(true).setValidated(null);
		Table before = source, after = target;
		assertThrows(SQLException.class, () -> alter(connection, before, after));
		statement(connection, "DELETE FROM fk_child");
		alter(connection, source, target);
		assertState(connection, "public", "fk_child", "fk_lifecycle", true, true);
		assertThrows(SQLException.class, () -> statement(connection, "INSERT INTO fk_child VALUES (9)"));
	}

	@Test
	void oracle23() throws Exception {
		try (var container = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")) {
			container.start();
			try (var connection = container.createConnection("")) {
				String schema = connection.getMetaData().getUserName().toUpperCase(java.util.Locale.ROOT);
				verifyUnvalidatedCheck(connection, schema);
				Table source = read(connection, schema, "lifecycle_items");
				statement(connection, "INSERT INTO \"lifecycle_items\" VALUES (1)");
				Table disabled = source.clone();
				disabled.getConstraints().get("ck_lifecycle").setEnforced(false).setValidated(null);
				var operations = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry()
						.getSqlFactory(disabled, SqlType.ALTER).createDiffSql(source.diff(disabled));
				assertEquals(SqlType.COMMENT, operations.getFirst().getSqlType());
				execute(connection, operations);
				assertState(connection, schema, "lifecycle_items", "ck_lifecycle", false, true);
				for (String dml : List.of("INSERT INTO \"lifecycle_items\" VALUES (1)",
						"UPDATE \"lifecycle_items\" SET \"id\" = 2", "DELETE FROM \"lifecycle_items\"")) {
					SQLException error = assertThrows(SQLException.class, () -> statement(connection, dml));
					assertEquals(25128, error.getErrorCode(), error.getMessage());
				}
				source = read(connection, schema, "lifecycle_items");
				Table writable = source.clone();
				writable.getConstraints().get("ck_lifecycle").setEnforced(false).setValidated(false);
				alter(connection, source, writable);
				statement(connection, "INSERT INTO \"lifecycle_items\" VALUES (-1)");
				statement(connection, "UPDATE \"lifecycle_items\" SET \"id\" = -2");
				statement(connection, "DELETE FROM \"lifecycle_items\"");
				source = read(connection, schema, "lifecycle_items");
				for (boolean enforced : new boolean[] { false, true }) {
					for (boolean validated : new boolean[] { false, true }) {
						Table target = source.clone();
						target.getConstraints().get("ck_lifecycle").setEnforced(enforced).setValidated(validated);
						alter(connection, source, target);
						assertState(connection, schema, "lifecycle_items", "ck_lifecycle", enforced, validated);
						source = read(connection, schema, "lifecycle_items");
					}
				}
			}
		}
	}

	@Test
	void sqlServer2022() throws Exception {
		try (var container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense()) {
			container.start();
			try (var connection = container.createConnection("")) {
				verifyUnvalidatedCheck(connection, "dbo");
				Table source = read(connection, "dbo", "lifecycle_items");
				Table target = source.clone();
				target.getConstraints().get("ck_lifecycle").setEnforced(false).setValidated(null);
				alter(connection, source, target);
				assertState(connection, "dbo", "lifecycle_items", "ck_lifecycle", false, false);
				source = read(connection, "dbo", "lifecycle_items");
				target = source.clone();
				target.getConstraints().get("ck_lifecycle").setEnforced(true).setValidated(null);
				alter(connection, source, target);
				assertState(connection, "dbo", "lifecycle_items", "ck_lifecycle", true, false);
			}
		}
	}

	@Test
	void mysql80() throws Exception {
		try (var container = new MySQLContainer("mysql:8.0")) {
			container.start();
			try (var connection = container.createConnection("")) {
				System.out.println("Lifecycle engine: MySQL " + connection.getMetaData().getDatabaseProductVersion());
				String schema = connection.getCatalog();
				Table table = table("lifecycle_items", schema);
				table.getConstraints().add(new CheckConstraint("ck_lifecycle", "id > 0").setEnforced(false));
				execute(connection, DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry()
						.createSql(table, SqlType.CREATE));
				Table source = read(connection, schema, "lifecycle_items");
				assertEquals(false, source.getConstraints().get("ck_lifecycle").getEnforced());
				statement(connection, "INSERT INTO lifecycle_items VALUES (-1)");
				Table target = source.clone();
				target.getConstraints().get("ck_lifecycle").setEnforced(true);
				Table before = source, after = target;
				assertThrows(SQLException.class, () -> alter(connection, before, after));
				statement(connection, "DELETE FROM lifecycle_items");
				alter(connection, source, target);
				assertEquals(true, read(connection, schema, "lifecycle_items").getConstraints().get("ck_lifecycle").getEnforced());
				assertThrows(SQLException.class, () -> statement(connection, "INSERT INTO lifecycle_items VALUES (-1)"));
			}
		}
	}

	private void verifyUnvalidatedCheck(Connection connection, String schema) throws Exception {
		Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		System.out.println("Lifecycle engine: " + connection.getMetaData().getDatabaseProductName() + " "
				+ connection.getMetaData().getDatabaseProductVersion());
		Table table = table("lifecycle_items", schema);
		execute(connection, dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
		String items = connection.getMetaData().getDatabaseProductName().contains("Oracle")
				? "\"lifecycle_items\"" : "lifecycle_items";
		statement(connection, "INSERT INTO " + items + " VALUES (-1)");
		String expression = connection.getMetaData().getDatabaseProductName().contains("Oracle")
				? "\"id\" > 0" : "id > 0";
		CheckConstraint check = new CheckConstraint("ck_lifecycle", expression).setEnforced(true).setValidated(false);
		table.getConstraints().add(check);
		execute(connection, dialect.createSqlFactoryRegistry().createSql(check, SqlType.CREATE));
		assertState(connection, schema, "lifecycle_items", "ck_lifecycle", true, false);
		assertThrows(SQLException.class, () -> statement(connection, "INSERT INTO " + items + " VALUES (-2)"));
		Table source = read(connection, schema, "lifecycle_items"), target = source.clone();
		target.getConstraints().get("ck_lifecycle").setValidated(true);
		assertThrows(SQLException.class, () -> alter(connection, source, target));
		statement(connection, "DELETE FROM " + items);
		alter(connection, source, target);
		assertState(connection, schema, "lifecycle_items", "ck_lifecycle", true, true);
		Table omitted = target.clone();
		omitted.getConstraints().get("ck_lifecycle").setEnforced(null).setValidated(null);
		assertTrue(dialect.createSqlFactoryRegistry().getSqlFactory(omitted, SqlType.ALTER)
				.createDiffSql(target.diff(omitted)).isEmpty());
	}

	private Table table(String name, String schema) {
		Table table = new Table(name).setSchemaName(schema);
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		return table;
	}

	private Table read(Connection connection, String schema, String name) throws Exception {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(schema);
		reader.setObjectName(name);
		return reader.getAllFull(connection).stream().filter(t -> name.equalsIgnoreCase(t.getName())).findFirst().orElseThrow();
	}

	private void assertState(Connection connection, String schema, String table, String name, boolean enforced, boolean validated)
			throws Exception {
		Constraint constraint = read(connection, schema, table).getConstraints().get(name);
		assertNotNull(constraint, name);
		assertEquals(enforced, constraint.getEnforced(), "enforced " + name);
		assertEquals(validated, constraint.getValidated(), "validated " + name);
		assertEquals(constraint.getEnforced(), constraint.clone().getEnforced());
		assertEquals(constraint.getValidated(), constraint.clone().getValidated());
		Table restored = SchemaUtils.readXml(new java.io.StringReader(read(connection, schema, table).asXml()));
		assertEquals(enforced, restored.getConstraints().get(name).getEnforced());
		assertEquals(validated, restored.getConstraints().get(name).getValidated());
	}

	private void alter(Connection connection, Table source, Table target) throws Exception {
		execute(connection, DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry()
				.getSqlFactory(target, SqlType.ALTER).createDiffSql(source.diff(target)));
	}

	private void execute(Connection connection, List<SqlOperation> operations) throws SQLException {
		for (var operation : operations) {
			System.out.println(operation.getSqlText());
			if (operation.getSqlType() == SqlType.COMMENT) continue;
			statement(connection, operation.getSqlText());
		}
	}

	private void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
