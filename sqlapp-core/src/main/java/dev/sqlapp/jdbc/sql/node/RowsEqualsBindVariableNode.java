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
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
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
 * ROW_EQUALS(PRIMARY_KEY) 句で利用する複数のバインド変数のノード
 *
 * @author satoh
 */
public class RowsEqualsBindVariableNode extends CommentNode {

	private String target;

	private String prefix;

	private Map<String, String> mapping = Collections.emptyMap();

	private List<String> columns;

	private ColumnSelectionStrategy keyType;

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

	public List<String> getColumns() {
		return columns == null ? null : Collections.unmodifiableList(columns);
	}

	void setColumns(final List<String> columns) {
		ensureMutable();
		this.columns = columns;
	}

	public Map<String, String> getMapping() {
		return Collections.unmodifiableMap(this.mapping);
	}

	void setMapping(final Map<String, String> mapping) {
		ensureMutable();
		this.mapping = mapping != null ? mapping : Collections.emptyMap();
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		this.expression = expression;
	}

	@Override
	void freezeSubtree() {
		if (columns != null) {
			columns = List.copyOf(columns);
		}
		if (mapping == null || mapping.isEmpty()) {
			mapping = Collections.emptyMap();
		} else {
			mapping = Collections.unmodifiableMap(mapping);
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
		final List<Row> rows = ContextSchemaLookup.getRowList(context);
		if (CommonUtils.isEmpty(rows)) {
			sqlParameters.addSql(" AND 1=0");
			return;
		}
		final TableRelation tableRelation = sqlParameters.getTableRelation();
		final TableRelation parentTableRelation;
		if (tableRelation == null
				&& ("ROOT".equalsIgnoreCase(getTarget()) || "PARENT".equalsIgnoreCase(getTarget()))) {
			throw new IllegalArgumentException("ROWS target " + getTarget() + " requires a TableRelation");
		}
		if ("ROOT".equalsIgnoreCase(getTarget())) {
			parentTableRelation = tableRelation.getRootTableRelation();
		} else if ("PARENT".equalsIgnoreCase(getTarget())) {
			parentTableRelation = tableRelation.getParentTableRelation();
		} else {
			parentTableRelation = tableRelation;
		}
		final var table = parentTableRelation != null ? parentTableRelation.getTable() : sqlParameters.getTable();
		if (table == null || ("PARENT".equalsIgnoreCase(getTarget()) && parentTableRelation == null)) {
			throw new IllegalArgumentException("ROWS requires a table and a resolvable target relation");
		}
		final SqlSignature sqlSignature = parentTableRelation != null
				? parentTableRelation.getOrCreateSqlSignature(rows)
				: new SqlSignature(table, rows);
		final ColumnsHolder columnsHolder;
		if (!CommonUtils.isEmpty(columns)) {
			final Set<Column> targetColumns = CommonUtils.linkedSet();
			final Map<Column, String> mappingNameMap = CommonUtils.map();
			for (int i = 0; i < columns.size(); i++) {
				final String name = columns.get(i);
				final Column column = table.getColumns().get(name);
				if (column == null) {
					throw new MissingColumnException(table, name, getMatchText());
				}
				final String mappingName = this.mapping.get(column.getName());
				if (mappingName != null) {
					mappingNameMap.put(column, mappingName);
				}
				targetColumns.add(column);
			}
			columnsHolder = new ColumnsHolder(targetColumns, rows, mappingNameMap);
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
			final BindParameterHolder holder = columnsHolder.addInParameters(dialect, rows, prefix, builder);
			sqlParameters.add(holder);
		});
		sqlParameters.addSql(builder.toString());
	}
}
