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

import java.util.List;
import java.util.function.Supplier;

import dev.sqlapp.data.schemas.function.AddDbObjectPredicate;
import dev.sqlapp.util.CommonUtils;

/**
 * Tableのコレクション
 * 
 */
public class TableCollection extends AbstractSchemaObjectCollection<Table>
		implements HasParent<Schema>, RowIteratorHandlerProperty<TableCollection>, NewElement<Table, TableCollection> {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -2475015269706867532L;

	/**
	 * コンストラクタ
	 */
	protected TableCollection() {
	}

	/**
	 * コンストラクタ
	 */
	protected TableCollection(Schema parent) {
		super(parent);
	}

	@Override
	protected Supplier<TableCollection> newInstance() {
		return () -> new TableCollection();
	}

	@Override
	public TableCollection clone() {
		return (TableCollection) super.clone();
	}

	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof TableCollection)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.Parent#getParent()
	 */
	@Override
	public Schema getParent() {
		return this.getSchema();
	}

	@Override
	protected TableCollectionXmlReaderHandler getDbObjectXmlReaderHandler() {
		return new TableCollectionXmlReaderHandler();
	}

	/**
	 * @param addDbObjectFilter the addDbObjectFilter to set
	 */
	@Override
	public void setAddDbObjectPredicate(AddDbObjectPredicate addDbObjectFilter) {
		super.setAddDbObjectPredicate(addDbObjectFilter);
		for (Table table : this) {
			table.setAddDbObjectFilter(addDbObjectFilter);
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.RowIteratorHandlerProperty#setRowIteratorHandler
	 * (dev.sqlapp.data.schemas.RowIteratorHandler)
	 */
	@Override
	public TableCollection setRowIteratorHandler(RowIteratorHandler rowIteratorHandler) {
		for (Table table : this) {
			table.setRowIteratorHandler(rowIteratorHandler);
		}
		return this;
	}

	/**
	 * create順にソートします。
	 */
	public TableCollection sortAsCreateOrder() {
		List<Table> c = SchemaUtils.getNewSortedTableList(this.inner, Table.TableOrder.CREATE);
		this.inner.clear();
		this.inner.addAll(c);
		renew();
		return this;
	}

	/**
	 * DROP順にソートします。
	 */
	public TableCollection sortAsDropOrder() {
		List<Table> c = SchemaUtils.getNewSortedTableList(this.inner, Table.TableOrder.DROP);
		this.inner.clear();
		this.inner.addAll(c);
		renew();
		return this;
	}

	@Override
	protected Supplier<Table> getElementSupplier() {
		return () -> new Table();
	}

	@Override
	public Table newElement() {
		return super.newElementInternal();
	}

	/**
	 * A table validates only its own objects. The only effect an appended table has
	 * on the existing tables is that their foreign keys can now resolve to it,
	 * which {@link #validateAppended(Table)} registers.
	 */
	@Override
	protected boolean supportsIncrementalAppend() {
		return true;
	}

	/**
	 * Registers the foreign keys of the existing tables that resolve to the
	 * appended table as its child relations, as validating those tables would.
	 */
	@Override
	protected void validateAppended(Table table) {
		final int size = this.inner.size();
		for (int i = 0; i < size; i++) {
			final Table other = this.inner.get(i);
			if (other == table || other.getConstraints() == null) {
				continue;
			}
			for (final Constraint constraint : other.getConstraints()) {
				if (constraint instanceof ForeignKeyConstraint fk && resolvesTo(fk, table)) {
					if (table.getChildRelations() == null) {
						table.setChildRelations(CommonUtils.list());
					}
					table.addChildRelation(fk);
				}
			}
		}
	}

	private static boolean resolvesTo(ForeignKeyConstraint fk, Table table) {
		final ReferenceColumnCollection relatedColumns = fk.getRelatedColumns();
		if (CommonUtils.isEmpty(relatedColumns)) {
			return false;
		}
		// Cheap name check first; getRelatedTable() walks up to the schema.
		final String name = fk.getRelatedTableName();
		if (relatedColumns.getTable() != table && !CommonUtils.eqIgnoreCase(name, table.getName())
				&& !CommonUtils.eqIgnoreCase(name, table.getSpecificName())) {
			return false;
		}
		return fk.getRelatedTable() == table;
	}

	@Override
	protected boolean beforeRemove(Table arg) {
		super.beforeRemove(arg);
		arg.setPartitionParent(null);
		return true;
	}

}
