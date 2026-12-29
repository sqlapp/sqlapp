/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussFunctionReader;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussTypeReader;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Schema;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussRoutineMetadataDockerTest {
	private final OpenGaussTestDatabase database = new OpenGaussTestDatabase();

	@BeforeAll
	void start() throws Exception {
		database.start();
	}

	@AfterAll
	void stop() {
		database.stop();
	}

	@Test
	void batchesRoutineTypesInPostgresMode() throws Exception {
		verifyRoutines(OpenGaussTestDatabase.PG_DATABASE, '"');
	}

	@Test
	void batchesRoutineTypesAndPreservesBackquotedNamesInBMode() throws Exception {
		verifyRoutines(OpenGaussTestDatabase.B_DATABASE, '`');
	}

	private void verifyRoutines(String db, char quote) throws Exception {
		try (var connection = database.connect(db, ""); var statement = connection.createStatement()) {
			String schema = "routine_inventory";
			String type = schema + "." + quote + "state  type" + quote;
			statement.execute("CREATE SCHEMA " + schema);
			try {
				statement.execute("CREATE TYPE " + type + " AS ENUM ('sad', 'ok')");
				for (int i = 0; i < 25; i++)
					statement.execute("CREATE FUNCTION " + schema + ".f" + i + "(x " + type + ", n integer[]) RETURNS "
							+ type + " AS 'SELECT x' LANGUAGE SQL");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = new OpenGaussFunctionReader(dialect);
				reader.setReaderOptions(new ReaderOptions());
				reader.setSchemaName(schema);
				AtomicInteger queries = new AtomicInteger();
				var functions = reader.getAllFull(CountingJdbc.wrap(connection,
						sql -> sql.contains("FROM pg_catalog.pg_type t"), queries));
				assertEquals(25, functions.size());
				assertEquals(1, queries.get(), "one type query for all routines and arguments");
				for (var function : functions) {
					assertEquals(type, function.getArguments().getFirst().getDataTypeName());
					assertEquals(type, function.getReturning().getDataTypeName());
					assertEquals(1, function.getArguments().get(1).getArrayDimension());
				}
			} finally {
				statement.execute("DROP SCHEMA " + schema + " CASCADE");
			}
		}
	}

	@Test
	void inventoriesAndRecreatesCompositeTypesInBMode() throws Exception {
		try (var connection = database.connect(OpenGaussTestDatabase.B_DATABASE, "");
				var statement = connection.createStatement()) {
			String schema = "composite_inventory";
			statement.execute("CREATE SCHEMA " + schema);
			try {
				statement.execute("CREATE TYPE " + schema + ".`state  type` AS ENUM ('sad', 'ok')");
				statement.execute("CREATE DOMAIN " + schema + ".code AS varchar(10)");
				statement.execute("CREATE TYPE " + schema + ".address AS (`City  Name` varchar(20), n integer, state "
						+ schema + ".`state  type`, code " + schema + ".code, states " + schema + ".`state  type`[])");
				String nativeField;
				try (var fields = statement.executeQuery("SELECT a.attname FROM pg_catalog.pg_attribute a"
						+ " JOIN pg_catalog.pg_class c ON c.oid=a.attrelid"
						+ " JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace"
						+ " WHERE n.nspname='" + schema + "' AND c.relname='address' AND a.attnum=1")) {
					assertTrue(fields.next());
					nativeField = fields.getString(1);
				}
				assertTrue(nativeField.contains("  "), "preserve internal identifier spaces");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = new OpenGaussTypeReader(dialect);
				reader.setReaderOptions(new ReaderOptions());
				reader.setSchemaName(schema);
				var types = reader.getAllFull(connection);
				assertEquals(1, types.size());
				var type = types.getFirst();
				assertEquals("address", type.getName());
				assertEquals(5, type.getColumns().size());
				assertEquals(nativeField, type.getColumns().getFirst().getName());
				Schema owner = new Schema(schema).setDialect(dialect);
				owner.getTypes().add(type);
				Schema restored = dev.sqlapp.data.schemas.SchemaUtils.readXml(new java.io.StringReader(owner.asXml()));
				type = restored.getTypes().getFirst();
				statement.execute("DROP TYPE " + schema + ".address");
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				for (var operation : registry.createSql(type, SqlType.CREATE))
					if (operation.getSqlType() != SqlType.COMMENT)
						statement.execute(operation.getSqlText());
				var recreated = reader.getAllFull(connection).getFirst();
				assertEquals(type.getColumns().size(), recreated.getColumns().size());
				assertEquals(nativeField, recreated.getColumns().getFirst().getName());
				assertEquals(20L, recreated.getColumns().getFirst().getLength());
				for (String name : new String[] { "state", "code", "states" }) {
					assertEquals(type.getColumns().get(name).getDataTypeName(), recreated.getColumns().get(name).getDataTypeName());
					assertEquals(type.getColumns().get(name).getArrayDimension(), recreated.getColumns().get(name).getArrayDimension());
				}
			} finally {
				statement.execute("DROP SCHEMA " + schema + " CASCADE");
			}
		}
	}
}
