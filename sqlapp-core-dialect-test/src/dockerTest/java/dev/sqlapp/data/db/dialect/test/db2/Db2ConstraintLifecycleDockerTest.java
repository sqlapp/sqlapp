/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class Db2ConstraintLifecycleDockerTest {
	@Test
	void checkEnforcementRoundTripAndValidation() throws Exception {
		try (var container = new SqlReadyDb2Container("icr.io/db2_community/db2:12.1.5.0")) {
			container.start();
			try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
				System.out.println("Lifecycle engine: " + connection.getMetaData().getDatabaseProductVersion());
				String schema = container.getUsername().toUpperCase(Locale.ROOT);
				Table table = new Table("LIFECYCLE_ITEMS").setSchemaName(schema);
				table.getColumns().add(new Column("ID").setDataType(DataType.INT));
				table.getConstraints().add(new CheckConstraint("CK_LIFECYCLE", "ID > 0").setEnforced(false));
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				for (var operation : registry.createSql(table, SqlType.CREATE)) {
					System.out.println(operation.getSqlText());
					statement.execute(operation.getSqlText());
				}
				var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(schema);
				reader.setObjectName(table.getName());
				Table before = reader.getAllFull(connection).getFirst();
				assertEquals(false, before.getConstraints().get("CK_LIFECYCLE").getEnforced());
				Table xml = SchemaUtils.readXml(new java.io.StringReader(before.asXml()));
				assertEquals(false, xml.getConstraints().get("CK_LIFECYCLE").getEnforced());
				statement.execute("INSERT INTO LIFECYCLE_ITEMS VALUES (-1)");
				Table after = before.clone();
				after.getConstraints().get("CK_LIFECYCLE").setEnforced(true);
				var operations = registry.getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
				assertFalse(operations.isEmpty());
				assertThrows(SQLException.class, () -> {
					for (var operation : operations) statement.execute(operation.getSqlText());
				});
				statement.execute("DELETE FROM LIFECYCLE_ITEMS");
				for (var operation : operations) {
					System.out.println(operation.getSqlText());
					statement.execute(operation.getSqlText());
				}
				assertEquals(true, reader.getAllFull(connection).getFirst().getConstraints().get("CK_LIFECYCLE").getEnforced());
				assertThrows(SQLException.class, () -> statement.execute("INSERT INTO LIFECYCLE_ITEMS VALUES (-1)"));
			}
		}
	}
}
