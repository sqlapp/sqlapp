/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * AutoNumber keys of an Access file. UCanAccess 5.5.0 cannot report the metadata
 * of its generated-key result, so the dialect reads it.
 */
class MdbGeneratedKeysTest {

	@TempDir
	Path directory;

	@Test
	void returnsAutoNumberKeysOfSqlAndEntities() throws Exception {
		try (Connection connection = DriverManager.getConnection("jdbc:ucanaccess://"
				+ directory.resolve("keys.accdb").toAbsolutePath() + ";newDatabaseVersion=V2010")) {
			final var dialect = DialectResolver.getInstance().getDialect(connection);
			// An Access AutoNumber is a Long Integer.
			final Table employee = WriteFixture.employee();
			employee.getColumns().get("id").setDataType(DataType.INT);
			// UCanAccess (5.4.0 and 5.5.0) fails on inserts that use the default 'n/a'.
			employee.getColumns().get("note").setDefaultValue(null);
			try (Statement statement = connection.createStatement()) {
				for (final SqlOperation operation : dialect.createSqlFactoryRegistry()
						.createSql(employee, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
			}
			connection.setAutoCommit(false);
			final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(ConnectionProvider.borrowed(connection))
					.schema(employee).register(Employee.class).build();

			final SqlUpdateResult result = jdbc.sql("INSERT INTO employee (code, name) VALUES (/*code*/'x', 'a')")
					.param("code", "A").updateAndReturnKeys();
			assertEquals(1, result.generatedKeys().size());
			final Object first = result.generatedKeys().getFirst().values().iterator().next();

			final Employee entity = new Employee(null, "B", "b", 1, "n");
			jdbc.insert(entity);
			assertNotNull(entity.getId());
			assertNotEquals(((Number) first).longValue(), entity.getId());
		}
	}
}
