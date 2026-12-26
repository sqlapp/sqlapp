/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package dev.sqlapp.data.db.command.migration.verification;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationDataTestDefinition;

class MigrationDataTestPlannerTest {

	@Test
	void infersNotNullAndPrimaryKeyUniqueness() {
		final Schema schema = new Schema("PUBLIC");
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR));
		table.setPrimaryKey("PK_CUSTOMER", table.getColumns().get("ID"));
		schema.getTables().add(table);

		final var tests = MigrationDataTestPlanner.infer(schema);

		assertEquals(2, tests.size());
		assertEquals(MigrationDataTestDefinition.Type.NOT_NULL, tests.get(0).type());
		assertEquals(MigrationDataTestDefinition.Type.UNIQUE, tests.get(1).type());
	}
}
