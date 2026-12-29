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
	}

	@Test
	void diffOperationOrderingReleasingAlterBeforeDropAndSurvivingReferenceBlocked() {
		// Original: schema s has Type T and Table tbl(col T)
		final Schema orig = new Schema("s");
		final Type origType = new Type("T");
		orig.getTypes().add(origType);
		final Table origTable = new Table("tbl");
		origTable.getColumns().add(new Column("col").setTypeStructure(TypeStructure.namedType("T")));
		orig.getTables().add(origTable);

		// Target 1: Table survives with col dropped, Type T dropped -> ALTER TABLE must precede DROP TYPE
		final Schema tgt1 = new Schema("s");
		final Table tgtTable1 = new Table("tbl");
		tgt1.getTables().add(tgtTable1);

		final SqlOperation dropType = new SqlOperation("DROP TYPE s.T", SqlType.DROP, origType, null);
		final SqlOperation alterTable = new SqlOperation("ALTER TABLE s.tbl DROP COLUMN col", SqlType.ALTER, origTable,
				tgtTable1);
		final List<SqlOperation> ordered = NamedTypeDependencyOrder.orderDiffOperations(orig, tgt1,
				List.of(dropType, alterTable));
		assertEquals(List.of(alterTable, dropType), ordered);

		// Target 2: Table still has col referencing T while T is dropped -> error
		final Schema tgt2 = new Schema("s");
		final Table tgtTable2 = new Table("tbl");
		tgtTable2.getColumns().add(new Column("col").setTypeStructure(TypeStructure.namedType("T")));
		tgt2.getTables().add(tgtTable2);
		assertThrows(IllegalArgumentException.class,
				() -> NamedTypeDependencyOrder.orderDiffOperations(orig, tgt2, List.of(dropType)));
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
}
