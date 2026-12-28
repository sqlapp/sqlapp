/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.schemas.properties.DataTypeLengthProperties;
import dev.sqlapp.data.db.dialect.Dialect;

/**
 * Appending to a {@link TableCollection} or {@link ColumnCollection} with
 * {@code add} refreshes only the appended element, yet leaves the same state as
 * validating the whole collection.
 */
public class IncrementalAppendTest {

	private static Table parent() {
		Table parent = new Table("parent");
		parent.getColumns().add("id", c -> c.setDataType(DataType.INT));
		return parent;
	}

	private static Table child() {
		Table child = new Table("child");
		child.getColumns().add("parent_id", c -> c.setDataType(DataType.INT));
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_child_parent").setRelatedTableName("parent");
		fk.getColumns().add(child.getColumns().get("parent_id"));
		fk.getRelatedColumns().add("id");
		child.getConstraints().add(fk);
		return child;
	}

	@Test
	public void parentAppendedAfterChildReceivesTheChildRelation() {
		Schema schema = new Schema("s");
		Table child = child();
		schema.getTables().add(child);
		Table parent = parent();
		schema.getTables().add(parent);
		ForeignKeyConstraint fk = child.getConstraints().getForeignKeyConstraints().get(0);
		assertSame(parent, fk.getRelatedTable());
		assertEquals(1, parent.getChildRelations().size());
		assertSame(fk, parent.getChildRelations().get(0));
	}

	@Test
	public void childAppendedAfterParentRegistersItsRelation() {
		Schema schema = new Schema("s");
		Table parent = parent();
		schema.getTables().add(parent);
		Table child = child();
		schema.getTables().add(child);
		assertEquals(1, parent.getChildRelations().size());
		assertSame(child.getConstraints().getForeignKeyConstraints().get(0), parent.getChildRelations().get(0));
	}

	@Test
	public void addOneByOneMatchesAddAll() {
		Schema single = new Schema("s");
		single.getTables().add(child());
		single.getTables().add(new Table("other"));
		single.getTables().add(parent());
		Schema bulk = new Schema("s");
		bulk.getTables().addAll(java.util.List.of(child(), new Table("other"), parent()));
		assertEquals(bulk.getTables().get("parent").getChildRelations().size(),
				single.getTables().get("parent").getChildRelations().size());
		assertEquals(bulk.getTables().get("other").getChildRelations().size(),
				single.getTables().get("other").getChildRelations().size());
		for (int i = 0; i < 3; i++) {
			assertEquals(i, single.getTables().get(i).getOrdinal());
			assertEquals(bulk.getTables().get(i).getName(), single.getTables().get(i).getName());
		}
	}

	/**
	 * Counts how often a column is validated: Column.validate() asks the dialect
	 * for its data type. A Dialect subclass, unlike a Table subclass, does not
	 * appear in the schema class scans of other tests.
	 */
	private static final class CountingDialect extends Dialect {
		private Column watched;
		private int validations;

		CountingDialect() {
			super(() -> null);
		}

		@Override
		public DbDataType<?> getDbDataType(final DataTypeLengthProperties<?> column) {
			if (column == watched) {
				validations++;
			}
			return super.getDbDataType(column);
		}
	}

	@Test
	public void appendingTablesDoesNotRevalidateExistingTables() {
		CountingDialect dialect = new CountingDialect();
		Schema schema = new Schema("s");
		schema.setDialect(dialect);
		Table first = new Table("first");
		first.getColumns().add(new Column("id").setDataType(DataType.INT));
		dialect.watched = first.getColumns().get("id");
		schema.getTables().add(first);
		final int afterFirstAdd = dialect.validations;
		assertTrue(afterFirstAdd > 0, "the dialect must observe column validation");
		for (int i = 0; i < 50; i++) {
			schema.getTables().add(new Table("t" + i));
		}
		assertEquals(afterFirstAdd, dialect.validations);
	}

	@Test
	public void appendedColumnsKeepOrdinalsAndLookups() {
		Table table = new Table("t");
		for (int i = 0; i < 20; i++) {
			table.getColumns().add(new Column("c" + i).setDataType(DataType.VARCHAR));
		}
		for (int i = 0; i < 20; i++) {
			Column column = table.getColumns().get("c" + i);
			assertSame(table.getColumns().get(i), column);
			assertEquals(i, column.getOrdinal());
		}
	}

	@Test
	public void sameNamedColumnStillMergesIntoTheExistingColumn() {
		Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.INT));
		table.getColumns().add(new Column("b").setDataType(DataType.INT));
		Column existing = table.getColumns().get("a");
		assertTrue(!table.getColumns().add(new Column("a").setDataType(DataType.BIGINT)));
		assertEquals(2, table.getColumns().size());
		assertSame(existing, table.getColumns().get("a"));
		assertEquals(DataType.BIGINT, existing.getDataType());
		assertEquals(1, table.getColumns().get("b").getOrdinal());
	}
}
