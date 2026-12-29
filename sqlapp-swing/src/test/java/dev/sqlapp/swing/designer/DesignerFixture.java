/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.nio.file.Files;
import java.nio.file.Path;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Small Schemas for the designer tests. */
final class DesignerFixture {
	private DesignerFixture() {
	}

	/** Customers, orders and details in a chain, and an isolated table. */
	static Schema schema() {
		final Schema schema = new Schema("S");
		final Table customers = table(schema, "CUSTOMERS", null);
		customers.setDisplayName("顧客");
		final Table orders = table(schema, "ORDERS", customers);
		table(schema, "DETAILS", orders);
		table(schema, "SETTINGS", null);
		return schema;
	}

	static Table table(final Schema schema, final String name, final Table parent) {
		final Table table = new Table(name);
		schema.getTables().add(table);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("PARENT").setDataType(DataType.INT));
		table.getColumns().add(new Column("REMARK").setDataType(DataType.VARCHAR).setLength(100));
		table.setPrimaryKey("PK_" + name, table.getColumns().get("ID"));
		if (parent != null)
			table.getConstraints().addForeignKeyConstraint("FK_" + name, table.getColumns().get("PARENT"),
					parent.getColumns().get("ID"));
		return table;
	}

	static Path write(final Schema schema, final Path file) throws Exception {
		Files.createDirectories(file.getParent());
		schema.writeXml(file.toFile());
		return file;
	}

	static TableKey key(final String name) {
		return new TableKey(null, "S", name);
	}
}
