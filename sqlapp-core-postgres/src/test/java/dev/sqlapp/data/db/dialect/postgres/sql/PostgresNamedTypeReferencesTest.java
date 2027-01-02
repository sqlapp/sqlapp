/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresUtils;
import dev.sqlapp.data.db.sql.Options;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.NamedTypeReferenceIdentity;
import dev.sqlapp.data.schemas.NamedTypeReferenceKind;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class PostgresNamedTypeReferencesTest {

	private static ResultSet mockColumnRow(final Map<String, Object> values) {
		return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getString" -> {
					final Object v = values.get(args[0]);
					yield v == null ? null : v.toString();
				}
				case "getInt" -> {
					final Object v = values.get(args[0]);
					yield v instanceof Number n ? n.intValue() : 0;
				}
				case "getLong" -> {
					final Object v = values.get(args[0]);
					yield v instanceof Number n ? n.longValue() : 0L;
				}
				case "getBoolean" -> {
					final Object v = values.get(args[0]);
					yield v instanceof Boolean b && b;
				}
				case "getObject" -> values.get(args[0]);
				case "wasNull" -> false;
				default -> null;
				});
	}

	@Test
	void metadataMappingCoversEnumCompositeRelationRowTypeAndZeroAttndimsArray() throws Exception {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);

		// 1. Named enum in same schema -> Domain binding with omitted schema
		final Column enumCol = new Column();
		PostgresUtils.setColumnMetadata(mockColumnRow(Map.ofEntries(
				Map.entry("nspname", "sales"), Map.entry("attname", "status"), Map.entry("typname", "mood"),
				Map.entry("atttypid", "16384"), Map.entry("type_name", "sales.mood"), Map.entry("typtype", "e"),
				Map.entry("declared_type_schema", "sales"), Map.entry("element_type_schema", "sales"),
				Map.entry("element_type_name", "mood"), Map.entry("element_typtype", "e"),
				Map.entry("is_array_type", 0), Map.entry("attndims", 0))), dialect, enumCol);
		assertEquals("mood", enumCol.getDomainName());
		assertNull(enumCol.getDomainSchemaName());
		assertEquals(DataType.DOMAIN, enumCol.getDataType());
		assertEquals(DomainReferenceSemantics.TYPE_NAME, enumCol.getDomainReferenceSemantics());
		assertEquals(0, enumCol.getArrayDimension());

		// 2. Standalone composite (typtype='c', relkind='c') with CTAS array (is_array_type=1, attndims=0)
		final Column compArrCol = new Column();
		PostgresUtils.setColumnMetadata(mockColumnRow(Map.ofEntries(
				Map.entry("nspname", "sales"), Map.entry("attname", "addrs"), Map.entry("typname", "_address"),
				Map.entry("atttypid", "16390"), Map.entry("type_name", "core.address"), Map.entry("typtype", "b"),
				Map.entry("declared_type_schema", "core"), Map.entry("element_type_schema", "core"),
				Map.entry("element_type_name", "address"), Map.entry("element_typtype", "c"),
				Map.entry("element_relkind", "c"), Map.entry("is_array_type", 1), Map.entry("attndims", 0))),
				dialect, compArrCol);
		assertEquals(TypeStructure.namedType("core", "address"), compArrCol.getTypeStructure());
		assertEquals(DataType.OTHER, compArrCol.getDataType());
		assertEquals(1, compArrCol.getArrayDimension());

		// 3. Relation row type (typtype='c', relkind='r') stays native-only
		final Column rowTypeCol = new Column();
		PostgresUtils.setColumnMetadata(mockColumnRow(Map.ofEntries(
				Map.entry("nspname", "sales"), Map.entry("attname", "rec"), Map.entry("typname", "orders"),
				Map.entry("atttypid", "16400"), Map.entry("type_name", "sales.orders"), Map.entry("typtype", "c"),
				Map.entry("declared_type_schema", "sales"), Map.entry("element_type_schema", "sales"),
				Map.entry("element_type_name", "orders"), Map.entry("element_typtype", "c"),
				Map.entry("element_relkind", "r"), Map.entry("is_array_type", 0), Map.entry("attndims", 0))),
				dialect, rowTypeCol);
		assertNull(rowTypeCol.getTypeStructure());
		assertNull(rowTypeCol.getDomainName());

		// 4. Domain-of-array stays Domain at arrayDimension 0
		final Column domOfArrayCol = new Column();
		PostgresUtils.setColumnMetadata(mockColumnRow(Map.ofEntries(
				Map.entry("nspname", "sales"), Map.entry("attname", "tags"), Map.entry("typname", "tag_list"),
				Map.entry("atttypid", "16410"), Map.entry("type_name", "sales.tag_list"), Map.entry("typtype", "d"),
				Map.entry("declared_type_schema", "sales"), Map.entry("element_type_schema", "pg_catalog"),
				Map.entry("element_type_name", "text"), Map.entry("element_typtype", "b"),
				Map.entry("is_array_type", 0), Map.entry("attndims", 0))), dialect, domOfArrayCol);
		assertEquals("tag_list", domOfArrayCol.getDomainName());
		assertEquals(0, domOfArrayCol.getArrayDimension());
	}

	@Test
	void compositeWithEnumAttributeRenameXmlRoundTripAndSchemaCreateOrder() throws Exception {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema schema = new Schema("sales");
		schema.setDialect(dialect);

		final Domain mood = new Domain("mood").setDataType(DataType.ENUM);
		mood.getValues().addAll(List.of("OPEN", "CLOSED"));
		schema.getDomains().add(mood);

		final Type itemInfo = new Type("item_info");
		itemInfo.getColumns().add(new TypeColumn("status").setDataType(DataType.DOMAIN).setDomainName("mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME));
		schema.getTypes().add(itemInfo);

		final Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT));
		orders.getColumns().add(new Column("info").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("item_info")).setArrayDimension(1));
		schema.getTables().add(orders);

		// Rename enum Domain and composite Type, round-trip XML, then generate CREATE SCHEMA
		mood.setName("order_mood");
		itemInfo.setName("order_item_info");

		final Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		restored.setDialect(dialect);
		final List<String> sqls = dialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList();

		int enumIdx = -1;
		int typeIdx = -1;
		int tableIdx = -1;
		for (int i = 0; i < sqls.size(); i++) {
			final String s = sqls.get(i);
			if (s.contains("CREATE TYPE") && s.contains("order_mood") && s.contains("AS ENUM")) {
				enumIdx = i;
			}
			if (s.contains("CREATE TYPE") && s.contains("order_item_info") && s.contains("sales.order_mood")) {
				typeIdx = i;
			}
			if (s.contains("CREATE TABLE") && s.contains("sales.order_item_info[]")) {
				tableIdx = i;
			}
		}
		assertTrue(enumIdx >= 0 && typeIdx >= 0 && tableIdx >= 0, "Unexpected SQLs: " + sqls);
		assertTrue(enumIdx < typeIdx && typeIdx < tableIdx, "Expected enum < composite < table: " + sqls);
	}

	@Test
	void merge150CastsNamedEnumAndCompositeColumns() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Table table = new Table("items");
		table.setSchemaName("sales");
		final Column id = new Column("id").setDataType(DataType.INT).setNotNull(true);
		final Column mood = new Column("mood").setDataType(DataType.DOMAIN).setDomainName("order_mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		final Column addr = new Column("addr").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("core", "address")).setArrayDimension(1);
		table.getColumns().add(id);
		table.getColumns().add(mood);
		table.getColumns().add(addr);
		table.setPrimaryKey("pk_items", id);

		final String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE).getFirst()
				.getSqlText();
		assertTrue(sql.contains("sales.order_mood"), "Expected effective schema qualification in MERGE cast: " + sql);
		assertTrue(sql.contains("core.address[]"), sql);
	}

	@Test
	void compositeRetainingCollateKeepsDefinitionThroughSetMetadataDetail() throws Exception {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Type composite = new Type("localized_label");
		composite.setSchemaName("sales");
		composite.setDefinition(
				List.of("CREATE TYPE sales.localized_label AS (label text COLLATE pg_catalog.\"C\")"));
		final TypeColumn attr = new TypeColumn("label").setDataType(DataType.VARCHAR).setDataTypeName("text");
		attr.setSchemaName("sales");
		attr.setTypeName("localized_label");

		final var reader = new dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeReader(dialect) {
			@Override
			protected dev.sqlapp.util.TripleKeyMap<String, String, String, List<TypeColumn>> getTableObjectKeyMap(
					java.sql.Connection connection, dev.sqlapp.data.db.metadata.TypeColumnReader colReader) {
				final var map = new dev.sqlapp.util.TripleKeyMap<String, String, String, List<TypeColumn>>();
				map.put(null, "sales", "localized_label", List.of(attr));
				return map;
			}

			void invokeDetail(final List<Type> types) throws java.sql.SQLException {
				setMetadataDetail(null, null, types);
			}
		};
		reader.invokeDetail(List.of(composite));
		assertFalse(composite.getDefinition().isEmpty(), "COLLATE-bearing composite must keep its definition");
		final String sql = dialect.createSqlFactoryRegistry().createSql(composite, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(sql.contains("COLLATE"), sql);
	}

	@Test
	void directTableAlterRejectsUnresolvedAddColumnUnderStrictMode() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Table orig = new Table("orders");
		orig.setSchemaName("sales");
		orig.getColumns().add(new Column("id").setDataType(DataType.INT));

		final Table target = orig.clone();
		target.getColumns().add(new Column("ext_col").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("ext", "missing")));

		final var registry = dialect.createSqlFactoryRegistry();
		final Options strictOpts = registry.getOptions().clone();
		strictOpts.setRequireResolvedNamedTypeReferences(true);
		registry.setOptions(strictOpts);

		final var diff = orig.diff(target);
		final var factory = registry.getSqlFactory(diff);
		assertThrows(IllegalArgumentException.class, () -> factory.createDiffSql(diff));
	}

	@Test
	void strictModeAndTrailingWarningBehaviorOnPartialTableCreate() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Table table = new Table("orders");
		table.setSchemaName("sales");
		table.getColumns().add(new Column("addr").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("core", "address")));

		// Default: succeeds, executable SQL first, warning comment trailing
		final List<SqlOperation> defaultOps = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
		assertEquals(SqlType.CREATE, defaultOps.getFirst().getSqlType());
		assertTrue(defaultOps.getFirst().getSqlText().contains("core.address"));
		assertEquals(SqlType.COMMENT, defaultOps.getLast().getSqlType());
		assertTrue(defaultOps.getLast().getSqlText().startsWith("-- WARNING:"));

		// Strict mode without prerequisite declaration -> fails
		final var strictRegistry = dialect.createSqlFactoryRegistry();
		final Options strictOpts = strictRegistry.getOptions().clone();
		strictOpts.setRequireResolvedNamedTypeReferences(true);
		strictRegistry.setOptions(strictOpts);
		assertThrows(IllegalArgumentException.class, () -> strictRegistry.createSql(table, SqlType.CREATE));

		// Strict mode with explicit prerequisite -> succeeds without warning
		strictOpts.getExternalNamedTypePrerequisites()
				.add(new NamedTypeReferenceIdentity(NamedTypeReferenceKind.TYPE, "core", "core", "address", null));
		strictRegistry.setOptions(strictOpts);
		final List<SqlOperation> declaredOps = strictRegistry.createSql(table, SqlType.CREATE);
		assertEquals(1, declaredOps.size());
		assertEquals(SqlType.CREATE, declaredOps.getFirst().getSqlType());
	}

	@Test
	void compositeCollationIsStructuredReadAndRegenerated() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema schema = new Schema("sales");
		schema.setDialect(dialect);

		final Type composite = new Type("labeled_t");
		composite.getColumns().add(new TypeColumn("label").setDataType(DataType.VARCHAR).setCollation("C"));
		composite.getColumns()
				.add(new TypeColumn("custom_label").setDataType(DataType.VARCHAR).setCollation("sales.my_coll"));
		schema.getTypes().add(composite);

		final List<SqlOperation> ops = dialect.createSqlFactoryRegistry().createSql(composite, SqlType.CREATE);
		assertEquals(1, ops.size(), ops.toString());
		final String sql = ops.getFirst().getSqlText();
		assertTrue(sql.contains("COLLATE \"C\"") || sql.contains("COLLATE C"), sql);
		assertTrue(sql.contains("COLLATE sales.my_coll") || sql.contains("COLLATE \"sales\".\"my_coll\""), sql);
	}

	@Test
	void compositeDefaultCollateDefinitionIsClearedWhileUnstructuredNonDefaultCollateIsPreserved() throws Exception {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Type withDefault = new Type("default_coll_t");
		withDefault.setSchemaName("sales");
		withDefault.setDefinition(
				List.of("CREATE TYPE sales.default_coll_t AS (label text COLLATE pg_catalog.\"default\")"));

		final Type withNonDefaultUnstructured = new Type("custom_coll_legacy_t");
		withNonDefaultUnstructured.setSchemaName("sales");
		withNonDefaultUnstructured
				.setDefinition(List.of("CREATE TYPE sales.custom_coll_legacy_t AS (label text COLLATE \"C\")"));

		final Type withNonDefaultStructured = new Type("custom_coll_modern_t");
		withNonDefaultStructured.setSchemaName("sales");
		withNonDefaultStructured
				.setDefinition(List.of("CREATE TYPE sales.custom_coll_modern_t AS (label text COLLATE \"C\")"));

		final var reader = new dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeReader(dialect) {
			@Override
			protected dev.sqlapp.data.db.metadata.TypeColumnReader newColumnFactory() {
				return new dev.sqlapp.data.db.metadata.TypeColumnReader(dialect) {
					@Override
					protected List<TypeColumn> doGetAll(java.sql.Connection connection,
							dev.sqlapp.data.parameter.ParametersContext context,
							dev.sqlapp.data.schemas.ProductVersionInfo productVersionInfo) {
						return List.of();
					}

					@Override
					public List<TypeColumn> getAllFull(java.sql.Connection connection) {
						final TypeColumn c1 = new TypeColumn("label").setDataType(DataType.VARCHAR);
						c1.setSchemaName("sales");
						c1.setTypeName("default_coll_t");
						final TypeColumn c2 = new TypeColumn("label").setDataType(DataType.VARCHAR);
						c2.setSchemaName("sales");
						c2.setTypeName("custom_coll_legacy_t");
						final TypeColumn c3 = new TypeColumn("label").setDataType(DataType.VARCHAR).setCollation("C");
						c3.setSchemaName("sales");
						c3.setTypeName("custom_coll_modern_t");
						return List.of(c1, c2, c3);
					}
				};
			}

			void runDetail(List<Type> types) throws java.sql.SQLException {
				setMetadataDetail(null, new dev.sqlapp.data.parameter.ParametersContext(), types);
			}
		};
		reader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		reader.runDetail(List.of(withDefault, withNonDefaultUnstructured, withNonDefaultStructured));

		assertTrue(withDefault.getDefinition().isEmpty(), "pg_catalog.default COLLATE should allow structured form");
		assertFalse(withNonDefaultUnstructured.getDefinition().isEmpty(),
				"Unstructured non-default COLLATE must preserve definition");
		assertTrue(withNonDefaultStructured.getDefinition().isEmpty(),
				"Structured non-default COLLATE on TypeColumn should clear definition");
	}

	/** PostgreSQL 15 and earlier state the locale of the database as the collation of the schema. */
	@Test
	void compositeAttributesDoNotInheritTheLocaleOfTheSchema() {
		var dialect = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("PostgreSQL", 15, 0);
		var schema = new dev.sqlapp.data.schemas.Schema("s").setDialect(dialect).setCollation("en_US.utf8");
		var type = new dev.sqlapp.data.schemas.Type("c").setDialect(dialect);
		schema.getTypes().add(type);
		for (String name : new String[] { "a", "b" })
			type.getColumns().add(new dev.sqlapp.data.schemas.TypeColumn(name).setDialect(dialect).setDataTypeName("text"));
		type.getColumns().get("b").setCollation("C");
		String sql = dialect.createSqlFactoryRegistry().createSql(type, dev.sqlapp.data.db.sql.SqlType.CREATE).getFirst()
				.getSqlText();
		org.junit.jupiter.api.Assertions.assertFalse(sql.contains("en_US"), sql);
		org.junit.jupiter.api.Assertions.assertTrue(sql.contains("COLLATE \"C\""), sql);
	}
}
