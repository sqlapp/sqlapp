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
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.PartitionFunction;
import dev.sqlapp.data.schemas.PartitionScheme;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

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

	private static List<SqlOperation> catalogDiff(int version, Catalog before, Catalog after,
			DefaultSchemaEqualsHandler handler) {
		Dialect dialect = SqlServerDialectResolver.getInstance().getDialect(version, 0);
		before.setDialect(dialect);
		after.setDialect(dialect);
		return dialect.createSqlFactoryRegistry().createSql(before.diff(after, handler));
	}

	private static Catalog catalogWithOrders(boolean partitioned) {
		Catalog catalog = new Catalog("app");
		Schema dbo = new Schema("dbo");
		catalog.getSchemas().add(dbo);

		Table orders = table(partitioned ? partitioning("ps_orders", "order_date") : null);
		orders.getColumns().add(new Column("status").setDataType(DataType.VARCHAR).setLength(20));

		UniqueConstraint pk = new UniqueConstraint("pk_orders", true, orders.getColumns().get("id"),
				orders.getColumns().get("order_date"));
		pk.setIndexType(IndexType.Clustered);
		orders.getConstraints().add(pk);

		Index ixStatus = new Index("ix_orders_status");
		ixStatus.getColumns().add(orders.getColumns().get("status"));
		orders.getIndexes().add(ixStatus);

		if (partitioned) {
			PartitionFunction pf = new PartitionFunction("pf_orders");
			pf.setDataType(DataType.DATE);
			pf.setBoundaryValueOnRight(true);
			pf.addValues("'2026-01-01'");
			catalog.getPartitionFunctions().add(pf);

			PartitionScheme ps = new PartitionScheme("ps_orders");
			ps.setPartitionFunctionName("pf_orders");
			ps.setTableSpaces("PRIMARY");
			catalog.getPartitionSchemes().add(ps);

			orders.setTableSpaceName((String) null);
			pk.getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "ps_orders");
			ixStatus.setPartitioning(partitioning("ps_orders", "order_date"));
			ixStatus.getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "ps_orders");
		} else {
			orders.setTableSpaceName("PRIMARY");
			pk.getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "PRIMARY");
			ixStatus.getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "PRIMARY");
		}

		dbo.getTables().add(orders);
		return catalog;
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 10, 13, 16 })
	void rejectsPlacementChangesOfTheTable(int version) {
		Partitioning[][] changes = { { null, partitioning("ps", "order_date") },
				{ partitioning("ps", "order_date"), partitioning("ps2", "order_date") },
				{ partitioning("ps", "order_date"), partitioning("ps", "id") } };
		for (Partitioning[] change : changes) {
			var e = assertThrows(IllegalArgumentException.class, () -> diff(version, table(change[0]),
					table(change[1]), new DefaultSchemaEqualsHandler()));
			assertTrue(e.getMessage().contains("dbo.orders"), e::getMessage);
		}
		// Omitting partitioning on target is preserved as no-diff by default
		assertEquals(List.of(),
				diff(version, table(partitioning("ps", "order_date")), table(null), new DefaultSchemaEqualsHandler()));
		// Explicit removal still throws
		var e = assertThrows(IllegalArgumentException.class, () -> diff(version,
				table(partitioning("ps", "order_date")), table(null),
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true)));
		assertTrue(e.getMessage().contains("dbo.orders"), e::getMessage);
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

		// Explicit removal with skipPartitionChanges also emits warning
		List<SqlOperation> removeWarn = diff(version, table(partitioning("ps", "order_date")), table(null),
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true).setSkipPartitionChanges(true));
		assertEquals(1, removeWarn.stream().filter(o -> o.getSqlType() == SqlType.COMMENT
				&& o.getSqlText().contains("ps(order_date) -> (not partitioned)")).count(), removeWarn::toString);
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
		// Default preserves partitioning when target is plain
		assertEquals(List.of(), diff(version, partitioned, plain, new DefaultSchemaEqualsHandler()));
		// Explicit removal moves the table onto the target filegroup
		String sql = sql(version, partitioned, plain, new DefaultSchemaEqualsHandler().setRemovePartitioning(true));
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
		// Default preserves partitioning when target omits it
		assertEquals(List.of(), diff(version, partitioned, plain, new DefaultSchemaEqualsHandler()));
		// Explicit removal without ON fails because the index would stay on the scheme
		assertThrows(IllegalArgumentException.class, () -> diff(version, partitioned, plain,
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true)));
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

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void catalogDiffIsEmptyWhenTargetOmitsPartitioning(int version) {
		Catalog db = catalogWithOrders(true);
		Catalog target = catalogWithOrders(false);
		List<SqlOperation> ops = catalogDiff(version, db, target, new DefaultSchemaEqualsHandler());
		assertEquals(List.of(), ops, () -> ops.stream().map(SqlOperation::getSqlText).collect(Collectors.joining("\n")));
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void catalogDiffAddsColumnAndPlacesNewAndModifiedIndexesOnDbScheme(int version) {
		Catalog db = catalogWithOrders(true);
		Catalog target = catalogWithOrders(false);
		Table targetOrders = target.getSchemas().get("dbo").getTables().get("orders");
		targetOrders.getColumns().add(new Column("memo").setDataType(DataType.VARCHAR).setLength(50));

		Index addedIdx = new Index("ix_orders_memo");
		addedIdx.getColumns().add(targetOrders.getColumns().get("memo"));
		addedIdx.getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "PRIMARY");
		targetOrders.getIndexes().add(addedIdx);

		// Modify existing index by adding an included column
		Index modifiedIdx = targetOrders.getIndexes().get("ix_orders_status");
		modifiedIdx.getIncludedColumns().add(targetOrders.getColumns().get("id"));

		List<SqlOperation> ops = catalogDiff(version, db, target, new DefaultSchemaEqualsHandler());
		List<String> sqls = ops.stream().map(o -> o.getSqlText().replaceAll("\\s+", " ")).toList();
		assertTrue(sqls.stream().noneMatch(s -> s.contains("DROP PARTITION")), sqls::toString);
		assertTrue(sqls.stream().noneMatch(s -> s.contains("[PRIMARY]")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("ALTER TABLE dbo.orders ADD memo")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("CREATE INDEX ix_orders_memo")
				&& s.contains("ON ps_orders ( order_date )")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("DROP INDEX ix_orders_status ON dbo.orders")),
				sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("CREATE INDEX ix_orders_status")
				&& s.contains("ON ps_orders ( order_date )")), sqls::toString);
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void catalogDiffDropsTableThenSchemeThenFunctionWhenTableRemoved(int version) {
		Catalog db = catalogWithOrders(true);
		Catalog target = catalogWithOrders(false);
		target.getSchemas().get("dbo").getTables().clear();

		List<String> sqls = catalogDiff(version, db, target, new DefaultSchemaEqualsHandler()).stream()
				.map(o -> o.getSqlText().replaceAll("\\s+", " ").trim()).toList();
		int dropTableIdx = indexOf(sqls, "DROP TABLE");
		int dropSchemeIdx = indexOf(sqls, "DROP PARTITION SCHEME");
		int dropFuncIdx = indexOf(sqls, "DROP PARTITION FUNCTION");
		assertTrue(dropTableIdx >= 0, sqls::toString);
		assertTrue(dropSchemeIdx > dropTableIdx, sqls::toString);
		assertTrue(dropFuncIdx > dropSchemeIdx, sqls::toString);
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 16 })
	void explicitRemovalDropsSchemeBeforeFunction(int version) {
		Catalog db = new Catalog("app");
		Schema dboDb = new Schema("dbo");
		db.getSchemas().add(dboDb);
		PartitionFunction pf = new PartitionFunction("pf_orders");
		pf.setDataType(DataType.DATE);
		db.getPartitionFunctions().add(pf);
		PartitionScheme ps = new PartitionScheme("ps_orders");
		ps.setPartitionFunctionName("pf_orders");
		db.getPartitionSchemes().add(ps);
		Table dbOrders = table(partitioning("ps_orders", "order_date"));
		clustered(dbOrders, partitioning("ps_orders", "order_date"));
		dboDb.getTables().add(dbOrders);

		Catalog target = new Catalog("app");
		Schema dboTarget = new Schema("dbo");
		target.getSchemas().add(dboTarget);
		Table targetOrders = table(null);
		clustered(targetOrders, null).getSpecifics().put(SqlServer2000IndexReader.FILE_GROUP_NAME, "PRIMARY");
		dboTarget.getTables().add(targetOrders);

		List<String> sqls = catalogDiff(version, db, target,
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true)).stream()
				.map(o -> o.getSqlText().replaceAll("\\s+", " ").trim()).toList();
		int moveIdx = indexOf(sqls, "CREATE CLUSTERED INDEX");
		int dropSchemeIdx = indexOf(sqls, "DROP PARTITION SCHEME");
		int dropFuncIdx = indexOf(sqls, "DROP PARTITION FUNCTION");
		assertTrue(moveIdx >= 0, sqls::toString);
		assertTrue(dropSchemeIdx > moveIdx, sqls::toString);
		assertTrue(dropFuncIdx > dropSchemeIdx, sqls::toString);
	}

	private static int indexOf(List<String> sqls, String token) {
		for (int i = 0; i < sqls.size(); i++) {
			if (sqls.get(i).contains(token)) {
				return i;
			}
		}
		return -1;
	}
}
