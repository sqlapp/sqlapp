/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class NamedTypeCommandBatchTest {

	@Test
	void generateSimpleSqlCommandOrdersCollectionViaBatchEntry() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema schema = new Schema("sales");
		schema.setDialect(dialect);

		// Add consumer composite BEFORE its referenced base composite in the TypeCollection
		final Type outer = new Type("outer_t");
		outer.getColumns().add(new TypeColumn("inner_f").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("base_t")));
		final Type base = new Type("base_t");
		base.getColumns().add(new TypeColumn("id").setDataType(DataType.INT));
		schema.getTypes().add(outer);
		schema.getTypes().add(base);

		final GenerateSimpleSqlCommand cmd = new GenerateSimpleSqlCommand();
		cmd.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
		cmd.setTarget(schema.getTypes());
		cmd.setSqlType(SqlType.CREATE);
		cmd.run();

		final List<String> sqls = cmd.getSqlOperations().stream().map(SqlOperation::getSqlText).toList();
		assertEquals(2, sqls.size(), sqls.toString());
		assertTrue(sqls.get(0).contains("base_t"), "base_t must precede outer_t: " + sqls);
		assertTrue(sqls.get(1).contains("outer_t"), "outer_t must follow base_t: " + sqls);
	}

	@Test
	void generateDiffSqlCommandUsesBatchDiffEntryAndAppendsTrailingWarnings() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema orig = new Schema("sales");
		orig.setDialect(dialect);
		final Schema target = new Schema("sales");
		target.setDialect(dialect);
		final Type t = new Type("t1");
		t.getColumns().add(new TypeColumn("d").setDataType(DataType.DOMAIN).setDomainSchemaName("ext")
				.setDomainName("missing_enum").setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME));
		target.getTypes().add(t);

		final GenerateDiffSqlCommand cmd = new GenerateDiffSqlCommand();
		cmd.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
		cmd.setOriginal(orig.getTypes());
		cmd.setTarget(target.getTypes());
		cmd.run();

		final List<SqlOperation> ops = cmd.getSqlOperations();
		assertTrue(ops.size() >= 2, ops.toString());
		assertEquals(SqlType.CREATE, ops.getFirst().getSqlType());
		assertEquals(SqlType.COMMENT, ops.getLast().getSqlType());
		assertTrue(ops.getLast().getSqlText().startsWith("-- WARNING:"));
	}

	@Test
	void generateDiffSqlCommandOrdersReversedAddedTypesInBatchDiff() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema orig = new Schema("sales");
		orig.setDialect(dialect);

		final Schema target = new Schema("sales");
		target.setDialect(dialect);
		// Consumer added BEFORE base in the collection diff
		final Type consumer = new Type("consumer");
		consumer.getColumns().add(new TypeColumn("x").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("base")));
		final Type base = new Type("base");
		base.getColumns().add(new TypeColumn("id").setDataType(DataType.INT));
		target.getTypes().add(consumer);
		target.getTypes().add(base);

		final GenerateDiffSqlCommand cmd = new GenerateDiffSqlCommand();
		cmd.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
		cmd.setOriginal(orig.getTypes());
		cmd.setTarget(target.getTypes());
		cmd.run();

		final List<String> sqls = cmd.getSqlOperations().stream().map(SqlOperation::getSqlText).toList();
		assertEquals(2, sqls.size(), sqls.toString());
		assertTrue(sqls.get(0).contains("sales.base"), "base must precede consumer: " + sqls);
		assertTrue(sqls.get(1).contains("sales.consumer") && sqls.get(1).contains("sales.base"),
				"consumer must qualify base with sales.base: " + sqls);
	}

	@Test
	void synchronizeSchemaCommandUsesBatchDiffOrderingAcrossDifferences() throws Exception {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema target = new Schema("sales");
		target.setDialect(dialect);
		final Type base = new Type("base");
		base.getColumns().add(new TypeColumn("id").setDataType(DataType.INT));
		final Type consumer = new Type("consumer");
		consumer.getColumns().add(new TypeColumn("x").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("base")));
		target.getTypes().add(base);
		target.getTypes().add(consumer);

		final var equalsHandler = new dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler();
		final var consumerDiff = new dev.sqlapp.data.schemas.DbObjectDifference((dev.sqlapp.data.schemas.DbObject<?>) null,
				consumer, equalsHandler);
		final var baseDiff = new dev.sqlapp.data.schemas.DbObjectDifference((dev.sqlapp.data.schemas.DbObject<?>) null,
				base, equalsHandler);

		final List<SqlOperation> executed = new java.util.ArrayList<>();
		final SynchronizeSchemaCommand cmd = new SynchronizeSchemaCommand();
		cmd.setSqlExecutor(ops -> executed.addAll(java.util.Arrays.asList(ops)));
		cmd.handle(List.of(consumerDiff, baseDiff), dialect.createSqlFactoryRegistry(), null, dialect);

		final List<String> sqls = executed.stream().map(SqlOperation::getSqlText).toList();
		assertEquals(2, sqls.size(), sqls.toString());
		assertTrue(sqls.get(0).contains("sales.base"), "base must precede consumer: " + sqls);
		assertTrue(sqls.get(1).contains("sales.consumer"), "consumer must follow base: " + sqls);
	}
}
