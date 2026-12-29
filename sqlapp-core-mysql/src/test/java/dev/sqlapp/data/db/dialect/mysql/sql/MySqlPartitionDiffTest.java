/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Partitions of a partitioned table are left out of a schema difference unless
 * {@code comparePartitions} is set.
 */
class MySqlPartitionDiffTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("mysql", 8, 0, 19);

	private Table table(int partitions) {
		Table table = new Table("events");
		table.setDialect(dialect);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		Partitioning partitioning = new Partitioning();
		partitioning.setPartitioningType(PartitioningType.Range);
		partitioning.getPartitioningColumns().add(table.getColumns().get("id"));
		for (int i = 0; i < partitions; i++) {
			partitioning.getPartitions().add(new Partition("p" + i).setHighValue((i + 1) * 100));
		}
		table.setPartitioning(partitioning);
		return table;
	}

	private List<String> sql(Table original, Table target, DefaultSchemaEqualsHandler handler) {
		return dialect.createSqlFactoryRegistry().createSql(original.diff(target, handler)).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void leavesAddedAndDroppedPartitionsOutByDefault() {
		assertEquals(List.of(), sql(table(2), table(3), new DefaultSchemaEqualsHandler()));
		assertEquals(List.of(), sql(table(3), table(2), new DefaultSchemaEqualsHandler()));
		assertTrue(table(2).equals(table(3), new DefaultSchemaEqualsHandler()));
	}

	@Test
	void comparesPartitionsWhenAsked() {
		DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler().setComparePartitions(true);
		List<String> added = sql(table(2), table(3), handler);
		assertEquals(1, added.size(), added::toString);
		assertTrue(added.get(0).contains("ADD PARTITION") && added.get(0).contains("p2"), added::toString);
		List<String> dropped = sql(table(3), table(2), handler);
		assertEquals(1, dropped.size(), dropped::toString);
		assertTrue(dropped.get(0).contains("DROP PARTITION") && dropped.get(0).contains("p2"), dropped::toString);
	}

	@Test
	void stillChangesThePartitionKey() {
		Table target = table(2);
		target.getPartitioning().setPartitioningType(PartitioningType.List);
		assertTrue(!sql(table(2), target, new DefaultSchemaEqualsHandler()).isEmpty());
	}

	@Test
	void preservesPartitioningWhenTargetOmitsItByDefault() {
		Table db = table(2);
		Table target = new Table("events");
		target.setDialect(dialect);
		target.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));

		assertEquals(List.of(), sql(db, target, new DefaultSchemaEqualsHandler()));

		// Adding a column and an index emits only those changes, never REMOVE PARTITIONING
		Table targetWithAdditions = target.clone();
		targetWithAdditions.getColumns().add(new Column("memo").setDataType(DataType.VARCHAR).setLength(50));
		Index idx = new Index("ix_events_memo");
		idx.getColumns().add(targetWithAdditions.getColumns().get("memo"));
		targetWithAdditions.getIndexes().add(idx);
		List<String> additionSql = sql(db, targetWithAdditions, new DefaultSchemaEqualsHandler());
		assertEquals(1, additionSql.size(), additionSql::toString);
		assertTrue(additionSql.get(0).contains("ADD memo"), additionSql::toString);
		assertTrue(additionSql.get(0).contains("ADD INDEX ix_events_memo"), additionSql::toString);
		assertTrue(!additionSql.get(0).contains("REMOVE PARTITIONING"), additionSql::toString);

		// Explicit removal emits REMOVE PARTITIONING
		List<String> removeSql = sql(db, target, new DefaultSchemaEqualsHandler().setRemovePartitioning(true));
		assertEquals(1, removeSql.size(), removeSql::toString);
		assertTrue(removeSql.get(0).contains("REMOVE PARTITIONING"), removeSql::toString);
	}

	@Test
	void dropsPartitionedTableWhenRemovedFromSchema() {
		Schema db = new Schema("app");
		db.setDialect(dialect);
		db.getTables().add(table(2));
		Schema target = new Schema("app");
		target.setDialect(dialect);
		List<String> dropSql = dialect.createSqlFactoryRegistry()
				.createSql(db.diff(target, new DefaultSchemaEqualsHandler())).stream().map(SqlOperation::getSqlText)
				.toList();
		assertEquals(1, dropSql.size(), dropSql::toString);
		assertTrue(dropSql.get(0).contains("DROP TABLE"), dropSql::toString);
	}
}
