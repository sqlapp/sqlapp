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

package dev.sqlapp.jdbc.sql.node;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
import dev.sqlapp.data.db.sql.RowComparisonOperator;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.db.sql.SqlSignature.ColumnsHolder;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.exceptions.MissingColumnException;
import dev.sqlapp.jdbc.sql.BindParameterHolder;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.TableRelationTreeHolder.TableRelation;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SqlBuilder;

/**
 * ROW 比較演算子で利用する複数のバインド変数のノード
 *
 * @author satoh
 */
public class RowComparisonOperatorBindVariableNode extends CommentNode {

	private String target;

	private String prefix;

	private RowComparisonOperator rowComparisonOperator;

	private Set<String> columns;

	private ColumnSelectionStrategy keyType;

	public RowComparisonOperator getRowComparisonOperator() {
		return rowComparisonOperator;
	}

	void setRowComparisonOperator(final RowComparisonOperator rowComparisonOperator) {
		ensureMutable();
		this.rowComparisonOperator = rowComparisonOperator;
	}

	public String getTarget() {
		return target;
	}

	void setTarget(final String target) {
		ensureMutable();
		this.target = target;
	}

	public ColumnSelectionStrategy getKeyType() {
		return keyType;
	}

	void setKeyType(final ColumnSelectionStrategy keyType) {
		ensureMutable();
		this.keyType = keyType;
	}

	public String getPrefix() {
		return prefix;
	}

	void setPrefix(final String prefix) {
		ensureMutable();
		this.prefix = prefix;
	}

	public Set<String> getColumns() {
		return columns == null ? null : Collections.unmodifiableSet(columns);
	}

	void setColumns(final Set<String> columns) {
		ensureMutable();
		this.columns = columns;
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		this.expression = expression;
	}

	@Override
	void freezeSubtree() {
		if (columns != null) {
			columns = Collections.unmodifiableSet(new LinkedHashSet<>(columns));
		}
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		// Binds dynamically from Table / TableRelation / Row key columns.
		out.add(ParameterDefinition.unknown());
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		addValues(sqlParameters, context, state);
		return true;
	}

	private void addValues(final SqlParameterCollection sqlParameters, final Object context,
			final EvaluationState state) {
		final Row row = sqlParameters.getRow();
		if (CommonUtils.isEmpty(row)) {
			return;
		}
		final TableRelation tableRelation = sqlParameters.getTableRelation();
		if (tableRelation == null
				&& ("ROOT".equalsIgnoreCase(getTarget()) || "PARENT".equalsIgnoreCase(getTarget()))) {
			throw new IllegalArgumentException("ROW target " + getTarget() + " requires a TableRelation");
		}
		final TableRelation parentTableRelation;
		if ("ROOT".equalsIgnoreCase(getTarget())) {
			parentTableRelation = tableRelation.getRootTableRelation();
		} else if ("PARENT".equalsIgnoreCase(getTarget())) {
			parentTableRelation = tableRelation.getParentTableRelation();
		} else {
			parentTableRelation = tableRelation;
		}
		final var table = parentTableRelation != null ? parentTableRelation.getTable() : sqlParameters.getTable();
		if (table == null || ("PARENT".equalsIgnoreCase(getTarget()) && parentTableRelation == null)) {
			throw new IllegalArgumentException("ROW requires a table and a resolvable target relation");
		}
		if (getRowComparisonOperator() == null) {
			throw new IllegalArgumentException("ROW requires a comparison operator. " + getMatchText());
		}
		final List<Row> rows = CommonUtils.list();
		rows.add(row);
		final SqlSignature sqlSignature = parentTableRelation != null
				? parentTableRelation.getOrCreateSqlSignature(rows)
				: new SqlSignature(table, rows);
		final ColumnsHolder columnsHolder;
		if (!CommonUtils.isEmpty(columns)) {
			final Set<Column> resolved = CommonUtils.linkedSet();
			columns.forEach(c -> {
				final Column column = table.getColumns().get(c);
				if (column == null) {
					throw new MissingColumnException(table, c, getMatchText());
				}
				resolved.add(column);
			});
			columnsHolder = new ColumnsHolder(resolved, rows);
		} else {
			if (getKeyType() != null) {
				columnsHolder = getKeyType().get(sqlSignature);
			} else {
				columnsHolder = ColumnSelectionStrategy.PRIMARY_KEY_OR_UNIQUE_KEY_OR_NOT_NULL_UNIQUE_INDEX
						.get(sqlSignature);
			}
		}
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final SqlBuilder builder = new SqlBuilder(dialect);
		builder.indent(1, () -> {
			builder.lineBreak();
			builder.space().and().space();
			final BindParameterHolder holder = getRowComparisonOperator().addOperator(dialect, columnsHolder, row,
					prefix, builder);
			sqlParameters.add(holder);
		});
		sqlParameters.addSql(builder.toString());
	}
}
