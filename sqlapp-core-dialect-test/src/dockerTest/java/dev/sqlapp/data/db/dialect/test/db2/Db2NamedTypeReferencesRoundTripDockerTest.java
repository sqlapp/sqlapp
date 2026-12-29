/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.ConnectionSqlExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeStructure;

/**
 * Real-database round-trip verification for Db2 12.1 named Type (ROW) and
 * Domain (DISTINCT) references across schemas: catalog read, XML persistence,
 * rename propagation, and cross-schema ordered recreation.
 */
class Db2NamedTypeReferencesRoundTripDockerTest {

	@TempDir
	Path tempDir;

	@Test
	void roundTripsDb2CrossSchemaDistinctAndRowTypesXmlRenameAndRecreate() throws Exception {
		try (SqlReadyDb2Container container = new SqlReadyDb2Container("icr.io/db2_community/db2:12.1.5.0")) {
			container.start();
			try (Connection connection = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
					container.getPassword())) {
				final Dialect dialect = DialectResolver.getInstance().getDialect(connection);

				try (var stmt = connection.createStatement()) {
					stmt.execute("CREATE SCHEMA TYPES_S");
					stmt.execute("CREATE SCHEMA APP_S");
					stmt.execute("CREATE TYPE TYPES_S.CODE_T AS VARCHAR(12) WITH COMPARISONS");
					stmt.execute("CREATE TYPE TYPES_S.BASE_ROW AS ROW (ID INTEGER, CODE TYPES_S.CODE_T)");
					stmt.execute("CREATE TYPE APP_S.OUTER_ROW AS ROW (BASE TYPES_S.BASE_ROW, NOTE VARCHAR(20))");
					stmt.execute("CREATE TABLE APP_S.ITEMS (ID INTEGER NOT NULL PRIMARY KEY, CODE TYPES_S.CODE_T)");
				}

				// 1. Read both schemas from real Db2 12.1
				final Catalog readCatalog = readTwoSchemas(dialect, connection, "TYPES_S", "APP_S");
				final Schema typesSchema = readCatalog.getSchemas().get("TYPES_S");
				final Schema appSchema = readCatalog.getSchemas().get("APP_S");
				assertNotNull(typesSchema);
				assertNotNull(appSchema);

				final Domain codeDom = typesSchema.getDomains().get("CODE_T");
				assertNotNull(codeDom);
				final Type baseRow = typesSchema.getTypes().get("BASE_ROW");
				assertNotNull(baseRow);
				assertEquals("CODE_T", baseRow.getColumns().get("CODE").getDomainName());
				assertNull(baseRow.getColumns().get("CODE").getDomainSchemaName());
				assertEquals(DomainReferenceSemantics.TYPE_NAME,
						baseRow.getColumns().get("CODE").getDomainReferenceSemantics());

				final Type outerRow = appSchema.getTypes().get("OUTER_ROW");
				assertNotNull(outerRow);
				assertEquals(TypeStructure.namedType("TYPES_S", "BASE_ROW"),
						outerRow.getColumns().get("BASE").getTypeStructure());

				final Table items = appSchema.getTables().get("ITEMS");
				assertNotNull(items);
				final Column codeCol = items.getColumns().get("CODE");
				assertEquals("TYPES_S", codeCol.getDomainSchemaName());
				assertEquals("CODE_T", codeCol.getDomainName());
				assertEquals(DomainReferenceSemantics.TYPE_NAME, codeCol.getDomainReferenceSemantics());

				// 2. Schema XML round-trip
				final Path xmlFile = tempDir.resolve("db2-catalog.xml");
				readCatalog.writeXml(xmlFile.toFile());
				final Catalog xmlCatalog = (Catalog) SchemaUtils.readXml(xmlFile.toFile());
				xmlCatalog.setDialect(dialect);
				assertEquals(TypeStructure.namedType("TYPES_S", "BASE_ROW"),
						xmlCatalog.getSchemas().get("APP_S").getTypes().get("OUTER_ROW").getColumns().get("BASE")
								.getTypeStructure());
				assertEquals("CODE_T",
						xmlCatalog.getSchemas().get("APP_S").getTables().get("ITEMS").getColumns().get("CODE")
								.getDomainName());

				// 3. Rename Domain and Row Type in XML-loaded catalog, drop original objects, recreate on real Db2 12.1
				xmlCatalog.getSchemas().get("TYPES_S").getDomains().get("CODE_T").setName("CODE_T_V2");
				xmlCatalog.getSchemas().get("TYPES_S").getTypes().get("BASE_ROW").setName("BASE_ROW_V2");

				final List<SqlOperation> createOps = dialect.createSqlFactoryRegistry().createSql(xmlCatalog,
						SqlType.CREATE);
				assertFalse(createOps.isEmpty());

				try (var stmt = connection.createStatement()) {
					stmt.execute("DROP TABLE APP_S.ITEMS");
					stmt.execute("DROP TYPE APP_S.OUTER_ROW");
					stmt.execute("DROP TYPE TYPES_S.BASE_ROW");
					stmt.execute("DROP TYPE TYPES_S.CODE_T");
					stmt.execute("DROP SCHEMA APP_S RESTRICT");
					stmt.execute("DROP SCHEMA TYPES_S RESTRICT");
				}
				new ConnectionSqlExecutor(connection).execute(createOps);

				// 4. Re-read recreated catalog from real Db2 12.1
				final Catalog recreated = readTwoSchemas(dialect, connection, "TYPES_S", "APP_S");
				assertNotNull(recreated.getSchemas().get("TYPES_S").getDomains().get("CODE_T_V2"));
				assertNotNull(recreated.getSchemas().get("TYPES_S").getTypes().get("BASE_ROW_V2"));
				assertEquals(TypeStructure.namedType("TYPES_S", "BASE_ROW_V2"),
						recreated.getSchemas().get("APP_S").getTypes().get("OUTER_ROW").getColumns().get("BASE")
								.getTypeStructure());
				assertEquals("CODE_T_V2",
						recreated.getSchemas().get("APP_S").getTables().get("ITEMS").getColumns().get("CODE")
								.getDomainName());
			}
		}
	}

	private static Catalog readTwoSchemas(final Dialect dialect, final Connection connection,
			final String schema1, final String schema2) {
		final Catalog catalog = new Catalog();
		catalog.setDialect(dialect);
		catalog.getSchemas().add(readSchema(dialect, connection, schema1));
		catalog.getSchemas().add(readSchema(dialect, connection, schema2));
		return catalog;
	}

	private static Schema readSchema(final Dialect dialect, final Connection connection, final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(name);
		return reader.getAllFull(connection).stream().filter(s -> name.equalsIgnoreCase(s.getName())).findFirst()
				.orElseThrow();
	}
}
