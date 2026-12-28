/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Table;

/**
 * An index taken out of its table to be replaced keeps its table name but not
 * its schema; the DROP of the replacement still names the schema.
 */
class CockroachAlterIndexSchemaTest {
	@Test
	void qualifiesTheDropWhenTheOriginalLeftItsTable() {
		var table = new Table("items").setSchemaName("s1");
		table.getColumns().add("label", c -> c.setDataType(DataType.VARCHAR));
		var index = table.getIndexes().add("by_label", table.getColumns().get("label"));
		index.setDefinition("CREATE INDEX by_label ON s1.items (label)");
		var target = index.clone().setDefinition("CREATE INDEX by_label ON s1.items (label DESC)");
		table.getIndexes().remove("by_label");
		table.getIndexes().add(target);
		var registry = new CockroachDB().createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		assertEquals(List.of("DROP INDEX s1.items@by_label", "CREATE INDEX by_label ON s1.items (label DESC)"),
				registry.createSql(index.diff(target)).stream().map(o -> o.getSqlText()).toList());
	}
}
