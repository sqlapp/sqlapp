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

/**
 * マテリアライズドビューのコレクション
 * 
 */
public final class MaterializedViewCollection extends TableCollection {

	/**
	 * コンストラクタ
	 */
	protected MaterializedViewCollection() {
	}

	@Override
	protected String getSimpleName() {
		return "materializedViews";
	}

	/**
	 * コンストラクタ
	 */
	protected MaterializedViewCollection(Schema parent) {
		super(parent);
	}

	@Override
	public MaterializedView get(int index) {
		return (MaterializedView) super.get(index);
	}

	@Override
	public MaterializedView get(String name) {
		return (MaterializedView) super.get(name);
	}

	@Override
	protected Supplier<TableCollection> newInstance() {
		return () -> new MaterializedViewCollection();
	}

	@Override
	public MaterializedViewCollection clone() {
		return (MaterializedViewCollection) super.clone();
	}

	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof MaterializedViewCollection)) {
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
		return new TableCollectionXmlReaderHandler(this.newInstance()) {

			@Override
			public String getLocalName() {
				return getSimpleName();
			}

			@Override
			protected void initializeSetValue() {
				super.initializeSetValue();
				setChild(newElement().getDbObjectXmlReaderHandler());
			}

			@Override
			protected TableCollection getInstance(Object parentObject, TableCollection obj) {
				if (parentObject instanceof Schema) {
					Schema schema = (Schema) parentObject;
					if (schema.getMaterializedViews() != null) {
						return schema.getMaterializedViews();
					}
				}
				return obj;
			}
		};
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
	public MaterializedViewCollection setRowIteratorHandler(RowIteratorHandler rowIteratorHandler) {
		for (Table table : this) {
			table.setRowIteratorHandler(rowIteratorHandler);
		}
		return this;
	}

	/**
	 * create順にソートします。
	 */
	public MaterializedViewCollection sortAsCreateOrder() {
		List<Table> c = SchemaUtils.getNewSortedTableList(this.inner, Table.TableOrder.CREATE);
		this.inner.clear();
		this.inner.addAll(c);
		renew();
		return this;
	}

	/**
	 * DROP順にソートします。
	 */
	public MaterializedViewCollection sortAsDropOrder() {
		List<Table> c = SchemaUtils.getNewSortedTableList(this.inner, Table.TableOrder.DROP);
		this.inner.clear();
		this.inner.addAll(c);
		renew();
		return this;
	}

	@Override
	protected Supplier<Table> getElementSupplier() {
		return () -> new MaterializedView();
	}

	@Override
	public Table newElement() {
		return super.newElementInternal();
	}
}
