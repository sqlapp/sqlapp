/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Table;

class TiDbAlterRegressionTest {
	private static Table table() {
		var table = new Table("events").setSchemaName("shop");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getColumns().add("created", c -> c.setDataType(DataType.TIMESTAMP));
		return table;
	}

	private static List<String> diff(TiDb75 dialect, Table original, Table target) {
		return dialect.createSqlFactoryRegistry().createSql(original.diff(target)).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void appliesTtlStateAndReplicaChangesInBothDirections() {
		for (var dialect : List.of(new TiDb75(), new TiDb76(), new TiDb856())) {
			var original = table();
			original.getSpecifics().putAll(java.util.Map.of(TiDB.TTL_COLUMN, "created", TiDB.TTL_INTERVAL, "7",
					TiDB.TTL_UNIT, "DAY", TiDB.TTL_ENABLE, "ON", TiDB.TIFLASH_REPLICAS, "1"));
			var target = original.clone();
			target.getSpecifics().put(TiDB.TTL_ENABLE, "OFF");
			target.getSpecifics().put(TiDB.TIFLASH_REPLICAS, "2");
			var sql = diff(dialect, original, target);
			assertTrue(sql.stream().anyMatch(s -> s.contains("TTL_ENABLE='OFF'")), sql.toString());
			assertTrue(sql.stream().anyMatch(s -> s.contains("SET TIFLASH REPLICA 2")), sql.toString());
			sql = diff(dialect, target, original);
			assertTrue(sql.stream().anyMatch(s -> s.contains("TTL_ENABLE='ON'")), sql.toString());
			assertTrue(sql.stream().anyMatch(s -> s.contains("SET TIFLASH REPLICA 1")), sql.toString());
			assertTrue(diff(dialect, original, original.clone()).isEmpty());
			assertEquals("ON", original.getSpecifics().get(TiDB.TTL_ENABLE));
		}
	}

	@Test
	void rejectsUnsupportedRemovalAndCreateOnlyOptions() {
		var original = table();
		original.getSpecifics().put(TiDB.AUTO_ID_CACHE, "10");
		var target = original.clone();
		target.getSpecifics().remove(TiDB.AUTO_ID_CACHE);
		assertThrows(UnsupportedOperationException.class, () -> diff(new TiDb75(), original, target));
		target.getSpecifics().put(TiDB.AUTO_ID_CACHE, "20");
		assertTrue(diff(new TiDb75(), original, target).stream().anyMatch(s -> s.contains("AUTO_ID_CACHE=20")));
		target.getSpecifics().put(TiDB.PRE_SPLIT_REGIONS, "2");
		assertThrows(UnsupportedOperationException.class, () -> diff(new TiDb75(), original, target));
	}

	@Test
	void separatesSameNameIndexReplacementAndRetainsOtherChanges() {
		var original = table();
		original.getIndexes().add("ix", original.getColumns().get("id"));
		var target = original.clone();
		target.getIndexes().get("ix").getColumns().clear();
		target.getIndexes().get("ix").getColumns().add(target.getColumns().get("created"));
		target.setRemarks("changed");
		for (var pair : List.of(List.of(original, target), List.of(target, original))) {
			var sql = diff(new TiDb76(), pair.get(0), pair.get(1));
			assertTrue(sql.size() >= 2, sql.toString());
			assertTrue(sql.getFirst().contains("DROP INDEX"), sql.toString());
			assertTrue(sql.stream().anyMatch(s -> s.contains("ADD INDEX")), sql.toString());
			assertFalse(sql.stream().anyMatch(s -> s.contains("DROP INDEX") && s.contains("ADD INDEX")), sql.toString());
			assertTrue(sql.stream().anyMatch(s -> s.contains("COMMENT")), sql.toString());
		}
	}

	@Test
	void preservesDisabledChecksAndChangesEnforcementWithoutRecreation() {
		for (var dialect : List.of(new TiDb75(), new TiDb76(), new TiDb856())) {
			var original = table();
			original.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(false));
			var sql = dialect.createSqlFactoryRegistry().createSql(original, SqlType.CREATE);
			assertTrue(sql.getFirst().getSqlText().contains("NOT ENFORCED"));
			var target = original.clone();
			target.getConstraints().get("ck").setEnforced(true);
			var alter = diff(dialect, original, target);
			assertEquals(1, alter.size());
			assertTrue(alter.getFirst().contains("ALTER CHECK"), alter.toString());
			assertFalse(alter.getFirst().contains("DROP"));
			assertTrue(diff(dialect, target, original).getFirst().contains("NOT ENFORCED"));
			target.getConstraints().get("ck").setEnforced(null);
			((CheckConstraint) target.getConstraints().get("ck")).setExpression("id > 1");
			alter = diff(dialect, original, target);
			assertTrue(alter.stream().anyMatch(s -> s.contains("NOT ENFORCED")), alter.toString());
		}
	}
}
