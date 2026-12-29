/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.ConnectionSqlExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;
import dev.sqlapp.jdbc.sql.JdbcHandler;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * Real-database round-trip verification for named Type and Domain references on
 * PostgreSQL 18.4: catalog read, CTAS array handling, row-type exclusion,
 * composite COLLATE preservation, XML persistence, cross-schema rename and
 * recreate, MERGE execution, and ALTER-before-DROP ordering.
 */
class PostgresNamedTypeReferencesRoundTripDockerTest {

	@TempDir
	Path tempDir;

	@Test
	void roundTripsCrossSchemaNamedTypesXmlRenameRecreateMergeAndDrop() throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer("postgres:18.4")) {
			container.start();
			try (Connection connection = container.createConnection("")) {
				final Dialect dialect = DialectResolver.getInstance().getDialect(connection);

				try (var stmt = connection.createStatement()) {
					stmt.execute("CREATE SCHEMA types_s");
					stmt.execute("CREATE SCHEMA app_s");
					stmt.execute("CREATE TYPE types_s.mood AS ENUM ('sad', 'ok', 'happy')");
					stmt.execute("CREATE DOMAIN types_s.pos_code AS varchar(10) CHECK (VALUE <> '')");
					stmt.execute("CREATE TYPE types_s.address AS ("
							+ "city varchar(20) COLLATE \"C\", "
							+ "mood types_s.mood, "
							+ "code types_s.pos_code, "
							+ "moods types_s.mood[])");
					stmt.execute("CREATE TYPE app_s.envelope AS ("
							+ "addr types_s.address, "
							+ "label text)");
					stmt.execute("CREATE TABLE app_s.orders ("
							+ "id integer PRIMARY KEY, "
							+ "mood types_s.mood, "
							+ "moods types_s.mood[], "
							+ "code types_s.pos_code, "
							+ "addr types_s.address, "
							+ "addrs types_s.address[], "
							+ "env app_s.envelope)");
					// Table row-type column (typtype='c', relkind='r') must stay native-only
					stmt.execute("CREATE TABLE app_s.order_audit (id integer PRIMARY KEY, snap app_s.orders)");
					// CTAS array column has attndims=0 in pg_attribute; must still bind as arrayDimension=1
					stmt.execute("CREATE TABLE app_s.ctas_orders AS SELECT mood, moods FROM app_s.orders");
				}

				// 1. Read schemas from real PostgreSQL 18.4
				final Catalog readCatalog = readTwoSchemas(dialect, connection, "types_s", "app_s");
				final Schema typesSchema = readCatalog.getSchemas().get("types_s");
				final Schema appSchema = readCatalog.getSchemas().get("app_s");
				assertNotNull(typesSchema);
				assertNotNull(appSchema);

				final Type address = typesSchema.getTypes().get("address");
				assertNotNull(address);
				assertTrue(address.getDefinition().isEmpty(),
						"Structured composite with COLLATE should clear definition: " + address.getDefinition());
				final TypeColumn cityAttr = address.getColumns().get("city");
				assertEquals("C", cityAttr.getCollation());
				assertEquals("mood", address.getColumns().get("mood").getDomainName());
				assertNull(address.getColumns().get("mood").getDomainSchemaName());
				assertEquals(DomainReferenceSemantics.TYPE_NAME,
						address.getColumns().get("mood").getDomainReferenceSemantics());
				assertEquals("pos_code", address.getColumns().get("code").getDomainName());
				assertEquals(1, address.getColumns().get("moods").getArrayDimension());

				final Type envelope = appSchema.getTypes().get("envelope");
				assertNotNull(envelope);
				assertTrue(envelope.getDefinition().isEmpty());
				assertEquals(TypeStructure.namedType("types_s", "address"),
						envelope.getColumns().get("addr").getTypeStructure());

				final Table orders = appSchema.getTables().get("orders");
				assertNotNull(orders);
				assertEquals("types_s", orders.getColumns().get("mood").getDomainSchemaName());
				assertEquals("mood", orders.getColumns().get("mood").getDomainName());
				assertEquals(0, orders.getColumns().get("mood").getArrayDimension());
				assertEquals(1, orders.getColumns().get("moods").getArrayDimension());
				assertEquals("pos_code", orders.getColumns().get("code").getDomainName());
				assertEquals(TypeStructure.namedType("types_s", "address"),
						orders.getColumns().get("addr").getTypeStructure());
				assertEquals(0, orders.getColumns().get("addr").getArrayDimension());
				assertEquals(TypeStructure.namedType("types_s", "address"),
						orders.getColumns().get("addrs").getTypeStructure());
				assertEquals(1, orders.getColumns().get("addrs").getArrayDimension());
				assertEquals(TypeStructure.namedType("envelope"),
						orders.getColumns().get("env").getTypeStructure());

				// Table row-type column must NOT bind as a Type
				final Column snapCol = appSchema.getTables().get("order_audit").getColumns().get("snap");
				assertNull(snapCol.getTypeStructure(), "Table row-type column must stay native-only");
				assertNull(snapCol.getDomainName());

				// CTAS array column (attndims=0) must still be bound as arrayDimension=1
				final Column ctasMoods = appSchema.getTables().get("ctas_orders").getColumns().get("moods");
				assertEquals("mood", ctasMoods.getDomainName());
				assertEquals(1, ctasMoods.getArrayDimension(), "CTAS array must not collapse to scalar");

				// 2. Schema XML round-trip
				final Path xmlFile = tempDir.resolve("catalog.xml");
				readCatalog.writeXml(xmlFile.toFile());
				final Catalog xmlCatalog = (Catalog) SchemaUtils.readXml(xmlFile.toFile());
				xmlCatalog.setDialect(dialect);
				// Verify XML preserved bindings and collation
				final Type xmlAddress = xmlCatalog.getSchemas().get("types_s").getTypes().get("address");
				assertEquals("C", xmlAddress.getColumns().get("city").getCollation());
				assertEquals("mood", xmlAddress.getColumns().get("mood").getDomainName());
				assertEquals(TypeStructure.namedType("types_s", "address"),
						xmlCatalog.getSchemas().get("app_s").getTables().get("orders").getColumns().get("addr")
								.getTypeStructure());

				// 3. Rename Type & Domain in XML-loaded catalog, drop original schemas, and recreate on real PG 18.4
				// Drop order_audit/ctas_orders from recreation check only if needed; keep full recreate clean
				xmlCatalog.getSchemas().get("app_s").getTables().remove("order_audit");
				final Domain moodDomain = xmlCatalog.getSchemas().get("types_s").getDomains().get("mood");
				moodDomain.setName("mood_v2");
				xmlAddress.setName("address_v2");

				final List<SqlOperation> createOps = dialect.createSqlFactoryRegistry().createSql(xmlCatalog,
						SqlType.CREATE);
				assertFalse(createOps.isEmpty());

				try (var stmt = connection.createStatement()) {
					stmt.execute("DROP SCHEMA app_s, types_s CASCADE");
				}
				new ConnectionSqlExecutor(connection).execute(createOps);

				// 4. Re-read recreated catalog from PG 18.4 and verify renamed types & COLLATE survived
				final Catalog recreated = readTwoSchemas(dialect, connection, "types_s", "app_s");
				assertNotNull(recreated.getSchemas().get("types_s").getDomains().get("mood_v2"));
				final Type recreatedAddr = recreated.getSchemas().get("types_s").getTypes().get("address_v2");
				assertNotNull(recreatedAddr);
				assertEquals("C", recreatedAddr.getColumns().get("city").getCollation());
				assertEquals("mood_v2", recreatedAddr.getColumns().get("mood").getDomainName());
				final Table recreatedOrders = recreated.getSchemas().get("app_s").getTables().get("orders");
				assertEquals("mood_v2", recreatedOrders.getColumns().get("mood").getDomainName());
				assertEquals(TypeStructure.namedType("types_s", "address_v2"),
						recreatedOrders.getColumns().get("addr").getTypeStructure());

				// 5. Real-DB MERGE_ROW with named enum & domain columns (verifies cast preservation!)
				final Table mergeTable = new Table("simple_orders");
				mergeTable.setSchemaName("app_s");
				mergeTable.setDialect(dialect);
				try (var stmt = connection.createStatement()) {
					stmt.execute("CREATE TABLE app_s.simple_orders ("
							+ "id integer PRIMARY KEY, "
							+ "mood types_s.mood_v2, "
							+ "code types_s.pos_code)");
				}
				final Table liveSimple = readTwoSchemas(dialect, connection, "types_s", "app_s")
						.getSchemas().get("app_s").getTables().get("simple_orders");
				final Row row1 = liveSimple.newRow();
				row1.put("id", 1);
				row1.put("mood", "happy");
				row1.put("code", "A1");
				final List<SqlOperation> mergeOps = dialect.createSqlFactoryRegistry().createSql(liveSimple,
						SqlType.MERGE);
				assertEquals(1, mergeOps.size(), mergeOps.toString());
				final var mergeNode = SqlParser.getInstance().parse(dialect, mergeOps.getFirst().getSqlText());
				final var params1 = new dev.sqlapp.data.parameter.ParametersContext();
				params1.put("id", 1);
				params1.put("mood", "happy");
				params1.put("code", "A1");
				new JdbcHandler(mergeNode).execute(connection, params1);
				// Update via same MERGE
				params1.put("mood", "ok");
				new JdbcHandler(mergeNode).execute(connection, params1);
				try (var stmt = connection.createStatement();
						var rs = stmt.executeQuery("SELECT mood::text, code::text FROM app_s.simple_orders WHERE id = 1")) {
					assertTrue(rs.next());
					assertEquals("ok", rs.getString(1));
					assertEquals("A1", rs.getString(2));
				}

				// 6. Real-DB ALTER-before-DROP ordering: drop column referencing a domain + drop that domain in one schema diff
				try (var stmt = connection.createStatement()) {
					stmt.execute("CREATE SCHEMA drop_s");
					stmt.execute("CREATE DOMAIN drop_s.tag_dom AS text");
					stmt.execute("CREATE TABLE drop_s.items (id integer PRIMARY KEY, tag drop_s.tag_dom)");
				}
				final Schema beforeDrop = readSchema(dialect, connection, "drop_s");
				final Schema afterDrop = beforeDrop.clone();
				afterDrop.getTables().get("items").getColumns().remove("tag");
				afterDrop.getDomains().remove("tag_dom");
				final var diff = beforeDrop.diff(afterDrop);
				final List<SqlOperation> dropDiffOps = dialect.createSqlFactoryRegistry().createSql(diff);
				assertFalse(dropDiffOps.isEmpty());
				new ConnectionSqlExecutor(connection).execute(dropDiffOps);

				final Schema verifiedDrop = readSchema(dialect, connection, "drop_s");
				assertNull(verifiedDrop.getDomains().get("tag_dom"));
				assertNull(verifiedDrop.getTables().get("items").getColumns().get("tag"));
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
		return reader.getAllFull(connection).stream().filter(s -> name.equals(s.getName())).findFirst().orElseThrow();
	}
}
