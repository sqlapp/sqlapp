/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2000IndexReader;
import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

/** A change of the partition scheme of a table is never dropped silently. */
class SqlServerTablePartitioningDiffTest {

	private static Partitioning partitioning(String scheme, String column) {
		Partitioning partitioning = new Partitioning();
		partitioning.setPartitionSchemeName(scheme);
		partitioning.getPartitioningColumns().add(column);
		return partitioning;
	}

	private static Table table(Partitioning partitioning) {
		Table table = new Table("orders").setSchemaName("dbo");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("order_date").setDataType(DataType.DATE).setNotNull(true));
		table.setPartitioning(partitioning);
		return table;
	}

	private static Index clustered(Table table, Partitioning partitioning) {
		Index index = new Index("cx_orders");
		index.setIndexType(IndexType.Clustered);
		index.getColumns().add(new Column("order_date"));
		index.setPartitioning(partitioning);
		table.getIndexes().add(index);
		return index;
	}

	private static List<SqlOperation> diff(int version, Table before, Table after,
			DefaultSchemaEqualsHandler handler) {
		Dialect dialect = SqlServerDialectResolver.getInstance().getDialect(version, 0);
		return dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER)
				.createDiffSql(before.diff(after, handler));
	}

	private static String sql(int version, Table before, Table after, DefaultSchemaEqualsHandler handler) {
		return diff(version, before, after, handler).stream().map(SqlOperation::getSqlText)
				.collect(Collectors.joining(";")).replaceAll("\\s+", " ");
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 10, 13, 16 })
	void rejectsPlacementChangesOfTheTable(int version) {
		Partitioning[][] changes = { { null, partitioning("ps", "order_date") },
				{ partitioning("ps", "order_date"), null },
				{ partitioning("ps", "order_date"), partitioning("ps2", "order_date") },
				{ partitioning("ps", "order_date"), partitioning("ps", "id") } };
		for (Partitioning[] change : changes) {
			var e = assertThrows(IllegalArgumentException.class, () -> diff(version, table(change[0]),
					table(change[1]), new DefaultSchemaEqualsHandler()));
			assertTrue(e.getMessage().contains("dbo.orders"), e::getMessage);
		}
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void skipWarnsAndKeepsConstraintChanges(int version) {
		Table before = table(null);
		before.getConstraints().add(new CheckConstraint("ck_old", "id > 0"));
		Table after = table(partitioning("ps", "order_date"));
		after.getConstraints().add(new CheckConstraint("ck_new", "id > 1"));
		List<SqlOperation> operations = diff(version, before, after,
				new DefaultSchemaEqualsHandler().setSkipPartitionChanges(true));
		String text = operations.stream().map(SqlOperation::getSqlText).collect(Collectors.joining(";"));
		assertTrue(text.contains("ck_old"), text);
		assertTrue(text.contains("ck_new"), text);
		assertEquals(1, operations.stream().filter(o -> o.getSqlType() == SqlType.COMMENT
				&& o.getSqlText().contains("(not partitioned) -> ps(order_date)")).count(), text);
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void clusteredIndexMovesTheTable(int version) {
		Table heap = table(null);
		Table plain = table(null);
		clustered(plain, null).getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "PRIMARY");
		Table partitioned = table(partitioning("ps", "order_date"));
		clustered(partitioned, partitioning("ps", "order_date"));
		for (Table before : new Table[] { heap, plain }) {
			String sql = sql(version, before, partitioned, new DefaultSchemaEqualsHandler());
			assertTrue(sql.contains("CREATE CLUSTERED INDEX"), sql);
			assertTrue(sql.contains("ON ps"), sql);
			assertEquals(before == plain, sql.startsWith("DROP INDEX cx_orders ON dbo.orders;"), sql);
		}
		String sql = sql(version, partitioned, plain, new DefaultSchemaEqualsHandler());
		assertTrue(sql.contains("CREATE CLUSTERED INDEX"), sql);
		assertTrue(sql.matches(".*ON ?\\[PRIMARY\\].*"), sql);
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void clusteredIndexWithoutThePlacementIsNotEnough(int version) {
		Table plain = table(null);
		clustered(plain, null);
		Table partitioned = table(partitioning("ps", "order_date"));
		clustered(partitioned, null);
		assertThrows(IllegalArgumentException.class,
				() -> diff(version, plain, partitioned, new DefaultSchemaEqualsHandler()));
		// without ON, the index would stay on the partition scheme
		assertThrows(IllegalArgumentException.class,
				() -> diff(version, partitioned, plain, new DefaultSchemaEqualsHandler()));
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void partitionListChangesKeepConstraintChanges(int version) {
		Table before = table(partitioning("ps", "order_date"));
		before.getPartitioning().getPartitions().add(new Partition("1"));
		Table after = before.clone();
		after.getPartitioning().getPartitions().add(new Partition("2"));
		after.getConstraints().add(new CheckConstraint("ck_new", "id > 1"));
		String sql = sql(version, before, after, new DefaultSchemaEqualsHandler().setComparePartitions(true));
		assertTrue(sql.contains("ck_new"), sql);
		assertFalse(sql.contains("WARNING"), sql);
	}
}
