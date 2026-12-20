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

package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.TableRelationTreeHolder.TableRelation;
import com.sqlapp.exceptions.MultipleRootTablesException;
import com.sqlapp.jdbc.sql.CorrelationStrategy;
import com.sqlapp.util.CommonUtils;

class TableRelationTreeHolderTest {

	/** A parent with a two-column key and a child that refers to it. */
	private static TableRelationTreeHolder compositeTree() {
		final Table parent = new Table("P");
		parent.getColumns().add(new Column("K1").setDataType(DataType.INT));
		parent.getColumns().add(new Column("K2").setDataType(DataType.INT));
		final Table child = new Table("C");
		child.getColumns().add(new Column("ID").setDataType(DataType.INT));
		child.getColumns().add(new Column("P1").setDataType(DataType.INT));
		child.getColumns().add(new Column("P2").setDataType(DataType.INT));
		final Schema schema = new Schema();
		schema.getTables().add(parent);
		schema.getTables().add(child);
		child.getConstraints().addForeignKeyConstraint("FK",
				new Column[] { child.getColumns().get("P1"), child.getColumns().get("P2") },
				new Column[] { parent.getColumns().get("K1"), parent.getColumns().get("K2") });
		return new TableRelationTreeHolder(parent, child);
	}

	private static Dialect dialect(final CorrelationStrategy strategy) {
		return new Dialect(null) {
			private static final long serialVersionUID = 1L;

			@Override
			public CorrelationStrategy getCorrelationStrategy() {
				return strategy;
			}
		};
	}

	@Test
	void newRowUsesTheSessionDialectBeforeTheTableDialect() {
		final Table detached = new Table("T");
		assertNull(detached.getDialect());
		assertNull(new TableRelation(detached).newRow().getInternalRowId());
		final TableRelation numbered = new TableRelationTreeHolder(List.of(detached), fk -> true,
				dialect(CorrelationStrategy.BY_SOURCE_ROWID)).getTableRelation(detached);
		assertEquals(0, numbered.newRow().getInternalRowId());
		assertEquals(1, numbered.newRow().getInternalRowId());

		final Table other = new Table("O");
		final Schema schema = new Schema();
		schema.getTables().add(other);
		schema.setDialect(dialect(CorrelationStrategy.BY_SOURCE_ROWID));
		assertEquals(0, new TableRelation(other).newRow().getInternalRowId());
		assertNull(new TableRelation(other, dialect(CorrelationStrategy.BY_KEY)).newRow().getInternalRowId());
	}

	private static Row row(final Table table, final Object... values) {
		final Row row = table.newRow();
		for (int i = 0; i < values.length; i++) {
			row.put(table.getColumns().get(i), values[i]);
		}
		return row;
	}

	@Test
	void linksRowsByEveryKeyColumnAndKeepsUnmatchedRows() {
		final TableRelation parents = compositeTree().getRootTableRelation();
		final TableRelation children = parents.getChildren().getFirst();
		final Row first = row(parents.getTable(), 1, 2);
		final Row swapped = row(parents.getTable(), 2, 1);
		final Row duplicate = row(parents.getTable(), 1, 2);
		final Row withNull = row(parents.getTable(), 3, null);
		parents.getRows().addAll(List.of(first, swapped, duplicate, withNull));
		final List<Row> rows = List.of(row(children.getTable(), 10, 2, 1), row(children.getTable(), 11, 1, 2),
				row(children.getTable(), 12, 9, 9), row(children.getTable(), 13, 3, null));
		children.linkParentRows(rows);
		assertSame(swapped, rows.get(0).getParentRow());
		assertSame(first, rows.get(1).getParentRow(), "the first parent of equal keys");
		assertNull(rows.get(2).getParentRow());
		assertSame(withNull, rows.get(3).getParentRow());
	}

	@Test
	void linkingReadsEachKeyOnce() {
		final AtomicInteger reads = new AtomicInteger();
		final TableRelation parents = compositeTree().getRootTableRelation();
		final TableRelation children = parents.getChildren().getFirst();
		final List<Row> rows = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			final int key = i;
			final Supplier<Integer> counted = () -> {
				reads.incrementAndGet();
				return key;
			};
			parents.getRows().add(row(parents.getTable(), counted, 0));
			rows.add(row(children.getTable(), i, counted, 0));
		}
		children.linkParentRows(rows);
		assertSame(parents.getRows().get(99), rows.get(99).getParentRow());
		assertEquals(200, reads.get());
	}

	private static List<Object> readChildren(final TableRelation parents, final TableRelation children,
			final Row parent) throws SQLException {
		parents.setRow(parent);
		final List<Object> ids = new ArrayList<>();
		while (children.next()) {
			ids.add(children.get().get("ID"));
		}
		return ids;
	}

	@Test
	void readingFollowsRowsAddedRemovedAndReplaced() throws SQLException {
		final TableRelation parents = compositeTree().getRootTableRelation();
		final TableRelation children = parents.getChildren().getFirst();
		final Row a = row(parents.getTable(), 1, 0);
		final Row b = row(parents.getTable(), 2, 0);
		parents.getRows().addAll(List.of(a, b));
		final List<Row> loaded = List.of(row(children.getTable(), 10, 1, 0), row(children.getTable(), 20, 2, 0),
				row(children.getTable(), 11, 1, 0));
		children.linkParentRows(loaded);
		children.setLoadedRows(loaded);
		assertEquals(List.of(10, 11), readChildren(parents, children, a));

		// Like newRow while the tree is read: visible once the parent is entered.
		final Row added = row(children.getTable(), 21, 2, 0);
		added.setParentRow(b);
		children.getRows().add(added);
		assertEquals(List.of(20, 21), readChildren(parents, children, b));

		children.getRows().remove(0);
		assertEquals(List.of(11), readChildren(parents, children, a));

		children.clearRows();
		assertEquals(List.of(), readChildren(parents, children, b));
		final Row next = row(children.getTable(), 30, 1, 0);
		next.setParentRow(a);
		children.getRows().add(next);
		assertEquals(List.of(30), readChildren(parents, children, a));
	}

	@Test
	void test() {
		TableRelationTreeHolder holder = new TableRelationTreeHolder(getTables());
		TableRelation tableRelation = holder.findFirst(trel -> "tabA".equals(trel.getTable().getName())).get();
		assertNull(tableRelation.getParent());
		assertEquals(2, tableRelation.getChildren().size());
		int i = 0;
		assertEquals("tabB", tableRelation.getChildren().get(i++).getTable().getName());
		assertEquals("tabD", tableRelation.getChildren().get(i++).getTable().getName());

		for (TableRelation tableRel : holder.getRelationTree().values()) {
			System.out.println("tableRel=" + tableRel);
		}
	}

	@Test
	void selectsTheRequestedForeignKeyWhenAChildHasMultipleParents() {
		List<Table> tables = getTables();
		Table child = tables.get(2);
		ForeignKeyConstraint selected = child.getConstraints().getForeignKeyConstraints().getFirst();
		Table alternativeParent = tables.getFirst();
		child.getConstraints().addForeignKeyConstraint("fk_alternative", child.getColumns().get("ID"),
				alternativeParent.getColumns().get("ID"));

		TableRelationTreeHolder holder = new TableRelationTreeHolder(tables,
				foreignKey -> foreignKey.getTable() != child || foreignKey == selected);

		assertEquals("tabB", holder.getTableRelation(child).getParent().getName());
	}

	@Test
	void rejectsMultipleParentForeignKeysWithoutASelection() {
		List<Table> tables = getTables();
		Table child = tables.get(2);
		Table alternativeParent = tables.getFirst();
		child.getConstraints().addForeignKeyConstraint("fk_alternative", child.getColumns().get("ID"),
				alternativeParent.getColumns().get("ID"));

		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> new TableRelationTreeHolder(tables));

		assertTrue(exception.getMessage().contains("Multiple parent foreign keys remain for table tabC"));
		assertTrue(exception.getMessage().contains("fk_alternative"));
		assertTrue(exception.getMessage().contains("fk_tabC"));
	}

	@Test
	void ignoresSelfReferenceToAnEquivalentTableInstance() {
		Table table = new Table("tabA");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getColumns().add(new Column("PARENT_ID").setDataType(DataType.INT));
		table.setPrimaryKey(table.getColumns().get("ID"));
		Table equivalent = new Table("TABA");
		equivalent.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getConstraints().addForeignKeyConstraint("fk_self", table.getColumns().get("PARENT_ID"),
				equivalent.getColumns().get("ID"));

		TableRelationTreeHolder holder = new TableRelationTreeHolder(table);

		TableRelation relation = holder.getTableRelation(table);
		assertEquals(table, relation.getTable());
		assertNull(relation.getParent());
	}

	@Test
	void ignoresAnUnresolvedForeignKeyOutsideTheTree() {
		Table table = new Table("tabA");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getColumns().add(new Column("PARENT_ID").setDataType(DataType.INT));
		table.setPrimaryKey(table.getColumns().get("ID"));
		ForeignKeyConstraint foreignKey = new ForeignKeyConstraint("fk_external");
		foreignKey.getColumns().add(table.getColumns().get("PARENT_ID"));
		foreignKey.setRelatedTableName("missing_parent");
		foreignKey.getRelatedColumns().add("ID");
		table.getConstraints().add(foreignKey);

		TableRelationTreeHolder holder = new TableRelationTreeHolder(table);

		assertNull(holder.getTableRelation(table).getParent());
	}

	@Test
	void keepsSameSchemaAndTableNamesDistinctAcrossCatalogs() {
		Catalog firstCatalog = new Catalog("CATALOG1");
		Schema firstSchema = new Schema("PUBLIC");
		firstCatalog.getSchemas().add(firstSchema);
		Table first = new Table("MEMBER");
		firstSchema.getTables().add(first);

		Catalog secondCatalog = new Catalog("CATALOG2");
		Schema secondSchema = new Schema("PUBLIC");
		secondCatalog.getSchemas().add(secondSchema);
		Table second = new Table("MEMBER");
		secondSchema.getTables().add(second);

		assertThrows(MultipleRootTablesException.class, () -> new TableRelationTreeHolder(first, second));
	}

	@Test
	void resolvesAParentRepresentedByAnEquivalentTableInstance() {
		Table parent = new Table("PARENT");
		parent.getColumns().add(new Column("ID").setDataType(DataType.INT));
		parent.setPrimaryKey(parent.getColumns().get("ID"));
		Table equivalentParent = new Table("parent");
		equivalentParent.getColumns().add(new Column("id").setDataType(DataType.INT));
		Table child = new Table("CHILD");
		child.getColumns().add(new Column("ID").setDataType(DataType.INT));
		child.getColumns().add(new Column("PARENT_ID").setDataType(DataType.INT));
		child.setPrimaryKey(child.getColumns().get("ID"));
		child.getConstraints().addForeignKeyConstraint("fk_parent", child.getColumns().get("PARENT_ID"),
				equivalentParent.getColumns().get("id"));

		TableRelationTreeHolder holder = new TableRelationTreeHolder(parent, child);

		assertEquals(parent, holder.getTableRelation(child).getParentTableRelation().getTable());
	}

	@Test
	void rejectsDuplicateQualifiedIdentityIgnoringCase() {
		Catalog catalog = new Catalog("CATALOG");
		Schema schema = new Schema("PUBLIC");
		catalog.getSchemas().add(schema);
		Table first = new Table("MEMBER");
		schema.getTables().add(first);
		Catalog equivalentCatalog = new Catalog("catalog");
		Schema equivalentSchema = new Schema("public");
		equivalentCatalog.getSchemas().add(equivalentSchema);
		Table second = new Table("member");
		equivalentSchema.getTables().add(second);

		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> new TableRelationTreeHolder(first, second));

		assertEquals("Duplicate table identity in relation tree: catalog.public.member", exception.getMessage());
	}

	@Test
	void rejectsAnEmptyTreeWithAnActionableMessage() {
		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> new TableRelationTreeHolder(List.of()));

		assertEquals("Table relation tree requires at least one table.", exception.getMessage());
	}

	@Test
	void rejectsACyclicTreeWithAnActionableMessage() {
		Table first = new Table("FIRST");
		first.getColumns().add(new Column("ID").setDataType(DataType.INT));
		first.getColumns().add(new Column("SECOND_ID").setDataType(DataType.INT));
		first.setPrimaryKey(first.getColumns().get("ID"));
		Table second = new Table("SECOND");
		second.getColumns().add(new Column("ID").setDataType(DataType.INT));
		second.getColumns().add(new Column("FIRST_ID").setDataType(DataType.INT));
		second.setPrimaryKey(second.getColumns().get("ID"));
		first.getConstraints().addForeignKeyConstraint("fk_second", first.getColumns().get("SECOND_ID"),
				second.getColumns().get("ID"));
		second.getConstraints().addForeignKeyConstraint("fk_first", second.getColumns().get("FIRST_ID"),
				first.getColumns().get("ID"));

		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> new TableRelationTreeHolder(first, second));

		assertEquals("Table relation tree contains no root table; check for a cyclic relationship.",
				exception.getMessage());
	}

	@Test
	void rejectsACycleDisconnectedFromTheSingleRoot() {
		Table root = table("ROOT", "ID", null);
		Table first = table("FIRST", "ID", "SECOND_ID");
		Table second = table("SECOND", "ID", "FIRST_ID");
		first.getConstraints().addForeignKeyConstraint("fk_second", first.getColumns().get("SECOND_ID"),
				second.getColumns().get("ID"));
		second.getConstraints().addForeignKeyConstraint("fk_first", second.getColumns().get("FIRST_ID"),
				first.getColumns().get("ID"));

		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> new TableRelationTreeHolder(root, first, second));

		assertTrue(exception.getMessage().contains("tables unreachable from root"));
		assertTrue(exception.getMessage().contains("FIRST"));
		assertTrue(exception.getMessage().contains("SECOND"));
	}

	private Table table(String name, String primaryKey, String foreignKey) {
		Table table = new Table(name);
		table.getColumns().add(new Column(primaryKey).setDataType(DataType.INT));
		if (foreignKey != null) {
			table.getColumns().add(new Column(foreignKey).setDataType(DataType.INT));
		}
		table.setPrimaryKey(table.getColumns().get(primaryKey));
		return table;
	}

	private List<Table> getTables() {
		List<Table> list = CommonUtils.list();
		Table table = new Table("tabA");
		table.getColumns().add(c -> {
			c.setName("ID");
			c.setDataType(DataType.INT);
		});
		table.getColumns().add(c -> {
			c.setName("TXT");
			c.setDataType(DataType.VARCHAR);
			c.setLength(15);
		});
		table.setPrimaryKey(table.getColumns().get("ID"));
		list.add(table);
		//
		Table tableb = new Table("tabB");
		tableb.getColumns().add(c -> {
			c.setName("ID");
			c.setDataType(DataType.INT);
		});
		tableb.getColumns().add(c -> {
			c.setName("PARENT_ID");
			c.setDataType(DataType.INT);
		});
		tableb.getColumns().add(c -> {
			c.setName("TXT");
			c.setDataType(DataType.VARCHAR);
			c.setLength(15);
		});
		tableb.setPrimaryKey(table.getColumns().get("ID"));
		addForeignKey(tableb, table, "PARENT_ID");
		list.add(tableb);
		//
		Table tablec = new Table("tabC");
		tablec.getColumns().add(c -> {
			c.setName("ID");
			c.setDataType(DataType.INT);
		});
		tablec.getColumns().add(c -> {
			c.setName("PARENT_ID");
			c.setDataType(DataType.INT);
		});
		tablec.getColumns().add(c -> {
			c.setName("TXT");
			c.setDataType(DataType.VARCHAR);
			c.setLength(15);
		});
		tablec.setPrimaryKey(table.getColumns().get("ID"));
		addForeignKey(tablec, tableb, "PARENT_ID");
		list.add(tablec);
		//
		Table tabled = new Table("tabD");
		tabled.getColumns().add(c -> {
			c.setName("ID");
			c.setDataType(DataType.INT);
		});
		tabled.getColumns().add(c -> {
			c.setName("PARENT_ID");
			c.setDataType(DataType.INT);
		});
		tabled.getColumns().add(c -> {
			c.setName("TXT");
			c.setDataType(DataType.VARCHAR);
			c.setLength(15);
		});
		tabled.setPrimaryKey(table.getColumns().get("ID"));
		addForeignKey(tabled, table, "PARENT_ID");
		list.add(tabled);
		return list;
	}

	private void addForeignKey(Table table, Table parent, String columnName) {
		String parentColumnName = CommonUtils.first(parent.getPrimaryKeyConstraint().getColumns()).getName();
		table.getConstraints().addForeignKeyConstraint("fk_" + table.getName(), table.getColumns().get(columnName),
				parent.getColumns().get(parentColumnName));

	}

}
