/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Verifies MariaDB schema diff preserves DB-side partitioning by default when
 * omitted from the target table definition.
 */
class MariadbPartitionDiffTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("mariadb", 11, 4, 0);

	private Table partitionedTable() {
		Table table = new Table("events");
		table.setDialect(dialect);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		Partitioning partitioning = new Partitioning();
		partitioning.setPartitioningType(PartitioningType.Range);
		partitioning.getPartitioningColumns().add(table.getColumns().get("id"));
		partitioning.getPartitions().add(new Partition("p0").setHighValue(100));
		partitioning.getPartitions().add(new Partition("p1").setHighValue(200));
		table.setPartitioning(partitioning);
		return table;
	}

	private Table plainTable() {
		Table table = new Table("events");
		table.setDialect(dialect);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		return table;
	}

	private List<String> sql(Table original, Table target, DefaultSchemaEqualsHandler handler) {
		return dialect.createSqlFactoryRegistry().createSql(original.diff(target, handler)).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void preservesPartitioningWhenTargetOmitsItByDefault() {
		Table db = partitionedTable();
		Table target = plainTable();
		assertEquals(List.of(), sql(db, target, new DefaultSchemaEqualsHandler()));

		Table targetWithAdditions = plainTable();
		targetWithAdditions.getColumns().add(new Column("memo").setDataType(DataType.VARCHAR).setLength(50));
		Index idx = new Index("ix_events_memo");
		idx.getColumns().add(targetWithAdditions.getColumns().get("memo"));
		targetWithAdditions.getIndexes().add(idx);

		List<String> additionSql = sql(db, targetWithAdditions, new DefaultSchemaEqualsHandler());
		assertEquals(1, additionSql.size(), additionSql::toString);
		assertTrue(additionSql.get(0).contains("ADD memo"), additionSql::toString);
		assertTrue(additionSql.get(0).contains("ADD INDEX ix_events_memo"), additionSql::toString);
		assertFalse(additionSql.get(0).contains("REMOVE PARTITIONING"), additionSql::toString);
	}

	@Test
	void removesPartitioningOnlyWhenRequested() {
		List<String> removeSql = sql(partitionedTable(), plainTable(),
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true));
		assertEquals(1, removeSql.size(), removeSql::toString);
		assertTrue(removeSql.get(0).contains("REMOVE PARTITIONING"), removeSql::toString);
	}

	@Test
	void dropsPartitionedTableWhenRemovedFromSchema() {
		Schema db = new Schema("app");
		db.setDialect(dialect);
		db.getTables().add(partitionedTable());
		Schema target = new Schema("app");
		target.setDialect(dialect);
		List<String> dropSql = dialect.createSqlFactoryRegistry()
				.createSql(db.diff(target, new DefaultSchemaEqualsHandler())).stream().map(SqlOperation::getSqlText)
				.toList();
		assertEquals(1, dropSql.size(), dropSql::toString);
		assertTrue(dropSql.get(0).contains("DROP TABLE"), dropSql::toString);
	}
}
