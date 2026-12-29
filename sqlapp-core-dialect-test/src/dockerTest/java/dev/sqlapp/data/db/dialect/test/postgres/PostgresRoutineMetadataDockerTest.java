/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.metadata.ReaderOptions;

class PostgresRoutineMetadataDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void readsCrossSchemaArgumentsDefaultsAndTableReturnsWithOneTypeQuery(String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new PostgreSQLContainer(image))) {
			ReusableTestcontainers.start(container);
			try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE SCHEMA routine_types");
				statement.execute("CREATE SCHEMA routine_inventory");
				String type = "routine_types.\"state  type\"";
				statement.execute("CREATE TYPE " + type + " AS ENUM ('sad', 'ok')");
				for (int i = 0; i < 25; i++)
					statement.execute("CREATE FUNCTION routine_inventory.f" + i + "(x " + type
							+ ", n integer[] DEFAULT ARRAY[1,2]) RETURNS " + type + " AS 'SELECT x' LANGUAGE SQL");
				statement.execute("CREATE FUNCTION routine_inventory.f_table(x " + type
						+ ") RETURNS TABLE (state " + type + ", n integer[]) AS 'SELECT x, ARRAY[1,2]' LANGUAGE SQL");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader().getSchemaReader().getFunctionReader();
				reader.setReaderOptions(new ReaderOptions());
				reader.setSchemaName("routine_inventory");
				AtomicInteger queries = new AtomicInteger();
				var functions = reader.getAllFull(CountingJdbc.wrap(connection,
						sql -> sql.contains("FROM pg_catalog.pg_type t"), queries));
				assertEquals(26, functions.size());
				assertEquals(1, queries.get(), image + ": one catalog query for all argument and return types");
				for (var function : functions) {
					assertEquals(type, function.getArguments().getFirst().getDataTypeName());
					if (function.getName().equals("f_table")) {
						assertEquals(type, function.getReturning().getTable().getColumns().get("state").getDataTypeName());
						assertEquals(1, function.getReturning().getTable().getColumns().get("n").getArrayDimension());
					} else {
						assertEquals(type, function.getReturning().getDataTypeName());
						assertEquals(1, function.getArguments().get(1).getArrayDimension());
						assertNotNull(function.getArguments().get(1).getDefaultValue());
					}
				}
				var privilegeReader = dialect.getCatalogReader().getRoutinePrivilegeReader();
				privilegeReader.setReaderOptions(new ReaderOptions());
				queries.set(0);
				var privileges = privilegeReader.getAllFull(CountingJdbc.wrap(connection,
						sql -> sql.contains("FROM pg_catalog.pg_type t"), queries));
				assertTrue(privileges.stream().anyMatch(p -> p.getObjectName().equals("f0")));
				assertTrue(privileges.stream().anyMatch(p -> p.getObjectName().equals("f_table")));
				assertEquals(1, queries.get(), "one type query for all routine privileges");
				System.out.println(image + ": verified 26 routines, cross-schema quoted types, defaults and TABLE returns");
			}
		}
	}
}
