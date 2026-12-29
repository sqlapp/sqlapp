/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class NamedTypeDependencyAndExecutorTest {

	private static Connection recordingConnection(final List<String> executed, final AtomicBoolean statementClosed,
			final AtomicBoolean connectionClosed) {
		final Statement stmt = (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
				new Class<?>[] { Statement.class }, (proxy, method, args) -> switch (method.getName()) {
				case "execute" -> {
					final String sql = (String) args[0];
					if (sql.stripLeading().startsWith("--")) {
						throw new SQLException("Comment-only SQL rejected by database: " + sql);
					}
					executed.add(sql);
					yield Boolean.FALSE;
				}
				case "close" -> {
					statementClosed.set(true);
					yield null;
				}
				default -> null;
				});
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "createStatement" -> stmt;
				case "close" -> {
					connectionClosed.set(true);
					yield null;
				}
				default -> null;
				});
	}

	@Test
	void executorsSkipSqlTypeCommentAndExecuteSetCommentAndDdl() throws Exception {
		final List<SqlOperation> ops = List.of(
				new SqlOperation("-- WARNING: unverified prerequisite", SqlType.COMMENT),
				new SqlOperation("CREATE TABLE t (id INT)", SqlType.CREATE),
				new SqlOperation("COMMENT ON TABLE t IS 'ok'", SqlType.SET_COMMENT),
				new SqlOperation("-- WARNING: trailing", SqlType.COMMENT));

		// ConnectionSqlExecutor (Collection and varargs)
		final List<String> exec1 = new ArrayList<>();
		final AtomicBoolean stmtClosed1 = new AtomicBoolean();
		final AtomicBoolean connClosed1 = new AtomicBoolean();
		new ConnectionSqlExecutor(recordingConnection(exec1, stmtClosed1, connClosed1), true).execute(ops);
		assertEquals(List.of("CREATE TABLE t (id INT)", "COMMENT ON TABLE t IS 'ok'"), exec1);
		assertTrue(stmtClosed1.get());
		assertTrue(connClosed1.get());

		final List<String> exec2 = new ArrayList<>();
		new ConnectionSqlExecutor(recordingConnection(exec2, new AtomicBoolean(), new AtomicBoolean()))
				.execute(ops.toArray(SqlOperation[]::new));
		assertEquals(List.of("CREATE TABLE t (id INT)", "COMMENT ON TABLE t IS 'ok'"), exec2);

		// DataSourceSqlExecutor (Collection and varargs, plus all-COMMENT)
		final List<String> exec3 = new ArrayList<>();
		final AtomicBoolean stmtClosed3 = new AtomicBoolean();
		final AtomicBoolean connClosed3 = new AtomicBoolean();
		final DataSource ds = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
				new Class<?>[] { DataSource.class }, (proxy, method, args) -> "getConnection".equals(method.getName())
						? recordingConnection(exec3, stmtClosed3, connClosed3)
						: null);
		new DataSourceSqlExecutor(ds).execute(ops);
		assertEquals(List.of("CREATE TABLE t (id INT)", "COMMENT ON TABLE t IS 'ok'"), exec3);
		assertTrue(stmtClosed3.get());
		assertTrue(connClosed3.get());

		exec3.clear();
		new DataSourceSqlExecutor(ds).execute(new SqlOperation("-- WARNING: only comment", SqlType.COMMENT));
		assertTrue(exec3.isEmpty());
	}

	@Test
	void baselinePreservingCreateOrderAndCycleDetection() {
		// Baseline: composite C, Domain D (based on C unmodeled), enum E with C depending on E -> E, C, D
		final Schema schema = new Schema("s");
		final Type c = new Type("C");
		final Domain d = new Domain("D").setDataType(DataType.OTHER).setDataTypeName("C");
		final Domain e = new Domain("E").setDataType(DataType.ENUM);
		c.getColumns().add(new TypeColumn("mood").setDomainName("E"));
		schema.getTypes().add(c);
		schema.getDomains().add(d);
		schema.getDomains().add(e);

		final List<AbstractSchemaObject<?>> ordered = NamedTypeDependencyOrder.sortForCreate(List.of(c, d, e));
		assertEquals(List.of(e, c, d), ordered);

		// Cycle detection reports full qualified path
		final Schema cyc = new Schema("sales");
		final Type a = new Type("a");
		final Type b = new Type("b");
		a.getColumns().add(new TypeColumn("f").setTypeStructure(TypeStructure.namedType("b")));
		b.getColumns().add(new TypeColumn("f").setTypeStructure(TypeStructure.namedType("a")));
		cyc.getTypes().add(a);
		cyc.getTypes().add(b);
		final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.sortForCreate(List.of(a, b)));
		assertTrue(ex.getMessage().contains("sales.a"));
		assertTrue(ex.getMessage().contains("sales.b"));

		// Single-Type self-referential cycle must be detected
		final Schema selfSchema = new Schema("self");
		final Type selfType = new Type("node");
		selfType.getColumns().add(new TypeColumn("next").setTypeStructure(TypeStructure.namedType("node")));
		selfSchema.getTypes().add(selfType);
		final IllegalArgumentException selfEx = assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.sortForCreate(List.of(selfType)));
		assertTrue(selfEx.getMessage().contains("self.node -> self.node"));

		// Multiple prerequisites visited in baseline order [C, B, D] with C referencing D then B -> [B, D, C]
		final Schema multi = new Schema("m");
		final Type mc = new Type("C");
		final Type mb = new Type("B");
		final Type md = new Type("D");
		mc.getColumns().add(new TypeColumn("first_d").setTypeStructure(TypeStructure.namedType("D")));
		mc.getColumns().add(new TypeColumn("second_b").setTypeStructure(TypeStructure.namedType("B")));
		multi.getTypes().add(mc);
		multi.getTypes().add(mb);
		multi.getTypes().add(md);
		assertEquals(List.of(mb, md, mc), NamedTypeDependencyOrder.sortForCreate(List.of(mc, mb, md)));
	}

	@Test
	void diffOperationOrderingReleasingAlterBeforeDropAndSurvivingReferenceBlocked() {
		// Original: schema s has Type T and Table tbl(col T, other INT)
		final Schema orig = new Schema("s");
		final Type origType = new Type("T");
		orig.getTypes().add(origType);
		final Table origTable = new Table("tbl");
		final Column origCol = new Column("col").setTypeStructure(TypeStructure.namedType("T"));
		final Column otherCol = new Column("other").setDataType(DataType.INT);
		origTable.getColumns().add(origCol);
		origTable.getColumns().add(otherCol);
		orig.getTables().add(origTable);

		// Target 1: Table survives with col dropped, Type T dropped -> ALTER TABLE DROP COLUMN col must precede DROP TYPE
		final Schema tgt1 = new Schema("s");
		final Table tgtTable1 = new Table("tbl");
		tgtTable1.getColumns().add(new Column("other").setDataType(DataType.INT));
		tgt1.getTables().add(tgtTable1);

		final SqlOperation dropType = new SqlOperation("DROP TYPE s.T", SqlType.DROP, origType, null);
		final SqlOperation alterDropCol = new SqlOperation("ALTER TABLE s.tbl DROP COLUMN col", SqlType.ALTER, origCol);
		final List<SqlOperation> ordered = NamedTypeDependencyOrder.orderDiffOperations(orig, tgt1,
				List.of(dropType, alterDropCol));
		assertEquals(List.of(alterDropCol, dropType), ordered);

		// Target 1 without any releasing operation in the list -> rejected
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.orderDiffOperations(orig, tgt1, List.of(dropType)));

		// Unrelated column ALTER on the same table must NOT satisfy releasing col -> rejected
		final SqlOperation unrelatedAlter = new SqlOperation("ALTER TABLE s.tbl DROP COLUMN other", SqlType.ALTER,
				otherCol);
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.orderDiffOperations(orig, tgt1, List.of(unrelatedAlter, dropType)));

		// Type-changing ALTER on col DOES release the reference
		final Column changedCol = new Column("col").setDataType(DataType.INT);
		final SqlOperation alterColType = new SqlOperation("ALTER TABLE s.tbl ALTER COLUMN col TYPE INT",
				SqlType.ALTER, origCol, changedCol);
		assertEquals(List.of(alterColType, dropType),
				NamedTypeDependencyOrder.orderDiffOperations(orig, tgt1, List.of(dropType, alterColType)));

		// Consuming Type rename or unrelated attribute DROP/ALTER must NOT release the reference to a dropped Type
		final Schema typeOrig = new Schema("s");
		final Type baseT = new Type("T");
		final Type consumerC = new Type("C");
		final TypeColumn refAttr = new TypeColumn("x").setTypeStructure(TypeStructure.namedType("T"));
		final TypeColumn otherAttr = new TypeColumn("other").setDataType(DataType.INT);
		consumerC.getColumns().add(refAttr);
		consumerC.getColumns().add(otherAttr);
		typeOrig.getTypes().add(baseT);
		typeOrig.getTypes().add(consumerC);

		final Schema typeTgt = new Schema("s");
		final Type renamedC2 = new Type("C2");
		typeTgt.getTypes().add(renamedC2);
		final SqlOperation renameTypeOp = new SqlOperation("ALTER TYPE s.C RENAME TO C2", SqlType.ALTER, consumerC,
				renamedC2);
		final SqlOperation dropBaseT = new SqlOperation("DROP TYPE s.T", SqlType.DROP, baseT, null);
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.orderDiffOperations(typeOrig, typeTgt, List.of(renameTypeOp, dropBaseT)));

		// Unrelated attribute DROP on consuming Type (bound to otherAttr or Type-level ALTER) must be rejected
		final SqlOperation dropOtherAttrOp = new SqlOperation("ALTER TYPE s.C DROP ATTRIBUTE other", SqlType.ALTER,
				otherAttr);
		assertThrows(IllegalArgumentException.class, () -> NamedTypeDependencyOrder.orderDiffOperations(typeOrig,
				typeTgt, List.of(dropOtherAttrOp, dropBaseT)));
		final SqlOperation typeLevelDropOtherOp = new SqlOperation("ALTER TYPE s.C DROP ATTRIBUTE other", SqlType.ALTER,
				consumerC, renamedC2);
		assertThrows(IllegalArgumentException.class, () -> NamedTypeDependencyOrder.orderDiffOperations(typeOrig,
				typeTgt, List.of(typeLevelDropOtherOp, dropBaseT)));

		// Dropping or retyping the referencing TypeColumn itself DOES release the reference
		final SqlOperation dropRefAttrOp = new SqlOperation("ALTER TYPE s.C DROP ATTRIBUTE x", SqlType.ALTER, refAttr);
		assertEquals(List.of(dropRefAttrOp, dropBaseT),
				NamedTypeDependencyOrder.orderDiffOperations(typeOrig, typeTgt, List.of(dropBaseT, dropRefAttrOp)));
		final TypeColumn changedRefAttr = new TypeColumn("x").setDataType(DataType.INT);
		final SqlOperation alterRefAttrOp = new SqlOperation("ALTER TYPE s.C ALTER ATTRIBUTE x TYPE INT", SqlType.ALTER,
				refAttr, changedRefAttr);
		assertEquals(List.of(alterRefAttrOp, dropBaseT),
				NamedTypeDependencyOrder.orderDiffOperations(typeOrig, typeTgt, List.of(dropBaseT, alterRefAttrOp)));

		// Full Type replacement (SqlType.CREATE with target Type free of the reference) DOES release the reference
		final SqlOperation replaceTypeOp = new SqlOperation("CREATE OR REPLACE TYPE s.C AS (other INT)", SqlType.CREATE,
				consumerC, renamedC2);
		assertEquals(List.of(replaceTypeOp, dropBaseT),
				NamedTypeDependencyOrder.orderDiffOperations(typeOrig, typeTgt, List.of(dropBaseT, replaceTypeOp)));

		// Target 2: Table still has col referencing T while T is dropped -> error
		final Schema tgt2 = new Schema("s");
		final Table tgtTable2 = new Table("tbl");
		tgtTable2.getColumns().add(new Column("col").setTypeStructure(TypeStructure.namedType("T")));
		tgt2.getTables().add(tgtTable2);
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.orderDiffOperations(orig, tgt2, List.of(dropType)));

		// CREATE operation storing its created object in original (existing factory convention)
		final Schema createOrig = new Schema("s");
		final Schema createTgt = new Schema("s");
		final Domain newDomain = new Domain("d_new").setDataType(DataType.INT);
		final Table newTable = new Table("t_new");
		newTable.getColumns().add(new Column("c").setDomainName("d_new"));
		createTgt.getDomains().add(newDomain);
		createTgt.getTables().add(newTable);
		final SqlOperation createTableOp = new SqlOperation("CREATE TABLE s.t_new (c s.d_new)", SqlType.CREATE,
				newTable);
		final SqlOperation createDomainOp = new SqlOperation("CREATE DOMAIN s.d_new AS INTEGER", SqlType.CREATE,
				newDomain);
		assertEquals(List.of(createDomainOp, createTableOp), NamedTypeDependencyOrder.orderDiffOperations(createOrig,
				createTgt, List.of(createTableOp, createDomainOp)));
	}

	@Test
	void crossSchemaDetectionInCatalog() {
		final Catalog catalog = new Catalog("cat");
		final Schema s1 = new Schema("s1");
		final Schema s2 = new Schema("s2");
		catalog.getSchemas().add(s1);
		catalog.getSchemas().add(s2);

		final Type t1 = new Type("t1");
		final Type t2 = new Type("t2");
		t1.getColumns().add(new TypeColumn("f").setTypeStructure(TypeStructure.namedType("s2", "t2")));
		s1.getTypes().add(t1);
		s2.getTypes().add(t2);

		assertTrue(NamedTypeDependencyOrder.hasCrossSchemaNamedTypeReferences(catalog));
		final List<AbstractSchemaObject<?>> ordered = NamedTypeDependencyOrder.sortForCreate(List.of(t1, t2));
		assertEquals(List.of(t2, t1), ordered);
	}

	@Test
	void ddlGenerationScopeRecognizesDetachedBatchTargetsAndDeduplicatesWarnings() {
		final Type detachedType = new Type("addr");
		detachedType.setSchemaName("sales");
		detachedType.getColumns().add(new TypeColumn("zip").setDataType(DataType.VARCHAR).setLength(10));

		final Table detachedTable = new Table("orders");
		detachedTable.setSchemaName("sales");
		detachedTable.getColumns().add(new Column("shipping").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("sales", "addr")));

		final Options strictOptions = new Options();
		strictOptions.setRequireResolvedNamedTypeReferences(true);

		// Standalone detached table fails strict validation
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDdlValidator.validateAndCollectWarnings(detachedTable, strictOptions));

		// With DdlGenerationScope containing the detached type, strict validation succeeds
		final DdlGenerationScope scope = DdlGenerationScope.of(strictOptions, List.of(detachedType, detachedTable));
		assertTrue(NamedTypeDdlValidator.validateAndCollectWarnings(detachedTable, scope).isEmpty());
		assertTrue(scope.toWarningOperations().isEmpty());

		// Repeated warnings in the same scope are deduplicated
		final Table t1 = new Table("a");
		t1.setSchemaName("sales");
		t1.getColumns().add(new Column("x").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("ext", "missing")));
		final DdlGenerationScope warnScope = DdlGenerationScope.of(new Options(), List.of(t1));
		final List<SqlOperation> first = NamedTypeDdlValidator.validateAndCollectWarnings(t1, warnScope);
		final List<SqlOperation> second = NamedTypeDdlValidator.validateAndCollectWarnings(t1, warnScope);
		assertEquals(1, first.size());
		assertTrue(second.isEmpty());
		assertEquals(1, warnScope.toWarningOperations().size());
	}

	@Test
	void nativeNameMismatchEmitsWarningOnlyForStaleTypeNameBindings() {
		final Schema schema = new Schema("sales");
		final Domain mood = new Domain("mood_v2").setDataType(DataType.VARCHAR);
		schema.getDomains().add(mood);

		final Table table = new Table("orders");
		final Column stale = new Column("state").setDataType(DataType.DOMAIN).setDataTypeName("old_mood")
				.setDomainName("mood_v2")
				.setDomainReferenceSemantics(dev.sqlapp.data.schemas.DomainReferenceSemantics.TYPE_NAME);
		final Column matchingArray = new Column("tags").setDataType(DataType.DOMAIN).setDataTypeName("sales.mood_v2[]")
				.setArrayDimension(1).setDomainName("mood_v2")
				.setDomainReferenceSemantics(dev.sqlapp.data.schemas.DomainReferenceSemantics.TYPE_NAME);
		final Column association = new Column("assoc").setDataType(DataType.INT).setDataTypeName("NUMBER")
				.setDomainName("mood_v2")
				.setDomainReferenceSemantics(dev.sqlapp.data.schemas.DomainReferenceSemantics.ASSOCIATION);
		table.getColumns().add(stale);
		table.getColumns().add(matchingArray);
		table.getColumns().add(association);
		schema.getTables().add(table);

		assertTrue(stale.inspectNamedTypeReference().diagnostics().stream()
				.anyMatch(d -> d.code() == dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code.NATIVE_NAME_MISMATCH));
		assertTrue(matchingArray.inspectNamedTypeReference().diagnostics().stream()
				.noneMatch(d -> d.code() == dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code.NATIVE_NAME_MISMATCH));
		assertTrue(association.inspectNamedTypeReference().diagnostics().stream()
				.noneMatch(d -> d.code() == dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code.NATIVE_NAME_MISMATCH));

		final List<SqlOperation> warnings = NamedTypeDdlValidator.validateAndCollectWarnings(table, new Options());
		assertEquals(1, warnings.size(), warnings.toString());
		assertEquals(SqlType.COMMENT, warnings.getFirst().getSqlType());
		assertTrue(warnings.getFirst().getSqlText().contains("OLD_MOOD")
				|| warnings.getFirst().getSqlText().contains("old_mood"), warnings.getFirst().getSqlText());
	}
}
