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

package dev.sqlapp.data.db.sql;

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * インデックス生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractCreateIndexFactory<S extends AbstractSqlBuilder<?>>
		extends AbstractCreateNamedObjectFactory<Index, S> implements AddTableObjectDetailFactory<Index, S> {

	@Override
	public List<SqlOperation> createSql(final Index obj) {
		final List<SqlOperation> sqlList = list();
		if (!createIndex(obj)) {
			return sqlList;
		}
		checkFeatures(obj);
		final S builder = createSqlBuilder();
		addCreateObject(obj, builder);
		addSql(sqlList, builder, SqlType.CREATE, obj);
		return sqlList;
	}

	/**
	 * Whether this factory writes {@link Index#getWhere()} of the index into the
	 * SQL, or rejects it with a message of its own. When {@code false},
	 * {@link #checkFeatures(Index)} rejects a predicate, so that it is never left
	 * out of the SQL silently.
	 *
	 * @param index the index to create
	 * @return {@code true} when this factory takes care of the predicate
	 */
	public boolean handlesWhere(final Index index) {
		return false;
	}

	/**
	 * Whether this factory writes {@link Index#getIncludedColumns()} of the index into the
	 * SQL, or rejects them with a message of its own; see
	 * {@link #handlesWhere(Index)}.
	 *
	 * @param index the index to create
	 * @return {@code true} when this factory takes care of the included columns
	 */
	public boolean handlesIncludes(final Index index) {
		return false;
	}

	/**
	 * Fails for a predicate or included columns that this factory would leave out
	 * of the SQL. Every override of
	 * {@link #addObjectDetail(Index, Table, AbstractSqlBuilder)} that does not call
	 * this implementation calls it first.
	 *
	 * @param index the index to create
	 * @throws IllegalArgumentException when the SQL would lose a part of the index
	 */
	protected void checkFeatures(final Index index) {
		final String what;
		if (!CommonUtils.isEmpty(index.getWhere()) && !handlesWhere(index)) {
			what = "a WHERE predicate";
		} else if (!index.getIncludedColumns().isEmpty() && !handlesIncludes(index)) {
			what = "included columns";
		} else {
			return;
		}
		throw new IllegalArgumentException("Index " + index.getName() + " has " + what + ", which sqlapp cannot"
				+ " create for " + (getDialect() == null ? "this database" : getDialect().getProductName())
				+ "; remove it, or create the index in a separate reviewed migration");
	}

	protected boolean createIndex(final Index obj) {
		final Table table = obj.getTable();
		if (!table.getConstraints().contains(obj.getName())) {
			return true;
		}
		return false;
	}

	@Override
	public void addCreateObject(final Index obj, final S builder) {
		builder.create();
		addObjectDetail(obj, obj.getTable(), builder);
	}

	/**
	 * インデックスを追加します
	 * 
	 * @param obj
	 * @param table
	 * @param builder
	 */
	@Override
	public void addObjectDetail(final Index obj, final Table table, final S builder) {
		checkFeatures(obj);
		addUnique(obj, table, builder);
		builder.name(obj, false);
		if (obj.getIndexType() != null && this.getDialect().supportsIndexType(table, obj, obj.getIndexType())) {
			builder.space()._add(obj.getIndexType());
		}
		if (table != null) {
			builder.on();
			if (obj.getSchemaName() != null && table.getSchemaName() != null
					&& !CommonUtils.eq(obj.getSchemaName(), table.getSchemaName())) {
				builder.name(table, true);
			} else {
				builder.name(table, this.getOptions().isDecorateSchemaName());
			}
		}
		builder.space()._add("(");
		int i = 0;
		for (final ReferenceColumn col : obj.getColumns()) {
			builder.comma(i > 0);
			addColumn(col, builder);
			i++;
		}
		builder.space()._add(")");
	}

	protected void addUnique(final Index obj, final Table table, final S builder) {
		builder.unique(obj.isUnique()).index().ifNotExists(table != null && this.getOptions().isCreateIfNotExists())
				.space();
	}

	protected void addColumn(final ReferenceColumn col, final S builder) {
		builder.name(col);
		if (col.getOrder() != null && col.getOrder() != Order.Asc) {
			builder.space()._add(col.getOrder());
		}
	}

}
