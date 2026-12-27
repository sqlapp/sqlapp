/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.RowCollection;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.TableRelationTreeHolder.TableRelation;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SeparatedStringBuilder;

/**
 * Schema-object (table, row, column) lookup and bind helpers used during
 * template evaluation and re-evaluation, kept out of {@link Node}.
 */
final class ContextSchemaLookup {

	private ContextSchemaLookup() {
	}

	static void initialize(final SqlParameterCollection sqlParameters, final Object context,
			final Consumer<SqlParameterCollection> initializer) {
		sqlParameters.setTable(getTable(context));
		final List<Row> rows = getRowList(context);
		if (initializer != null) {
			initializer.accept(sqlParameters);
		}
		if (sqlParameters.getTable() != null) {
			sqlParameters.deferSqlSignature(rows != null ? rows : sqlParameters.getTable().getRows());
		}
	}

	static Object evalValueAndSetDataType(final Node node, final Object context, final BindParameter parameter,
			final EvaluationState state) {
		final Column column = getColumn(context, parameter.getName());
		if (column != null) {
			// Retain precision/scale for column-aware JDBC handlers without changing
			// the expression used to evaluate this parameter on subsequent rows.
			final String parameterName = parameter.getName();
			parameter.setColumn(column);
			parameter.setName(parameterName);
			if (context instanceof Row row) {
				return row.get(column);
			}
			return node.evalExpression(parameter.getName(), context, state);
		}
		return node.evalExpression(parameter.getName(), context, state);
	}

	static Column getColumn(final Row row, final String key) {
		if (row == null) {
			return null;
		}
		if (row.getParent() != null && row.getParent().getParent() != null) {
			return row.getParent().getParent().getColumns().get(key);
		}
		return null;
	}

	static Column getColumn(final Object context, final String key) {
		if (context == null) {
			return null;
		}
		if (context instanceof ParametersContext param) {
			return param.getColumn(key);
		} else if (context instanceof Table param) {
			return param.getColumns().get(key);
		} else if (context instanceof TableRelation param) {
			return param.getTable().getColumns().get(key);
		} else if (context instanceof Row row) {
			return getColumn(row, key);
		} else if (context instanceof List<?> list) {
			final Object first = CommonUtils.first(list);
			return getColumn(first, key);
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	static Table getTable(final Object context) {
		Table table = getTableFromContext(context);
		if (table != null) {
			return table;
		}
		if (context instanceof Map<?, ?>) {
			for (final Map.Entry<Object, Object> entry : ((Map<Object, Object>) context).entrySet()) {
				table = getTableFromContext(entry.getValue());
				if (table != null) {
					return table;
				}
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	static List<Row> getRowList(final Object context) {
		List<Row> rows = getRowListFromContext(context);
		if (rows != null) {
			return rows;
		}
		if (context instanceof Map<?, ?>) {
			for (final Map.Entry<Object, Object> entry : ((Map<Object, Object>) context).entrySet()) {
				rows = getRowListFromContext(entry.getValue());
				if (rows != null) {
					return rows;
				}
			}
		}
		return null;
	}

	static boolean hasRowNo(final List<Row> rows) {
		for (final Row row : rows) {
			if (SchemaUtils.getInternalRowId(row) != null) {
				return true;
			}
		}
		return false;
	}

	static String getQuestionText(final int size) {
		final SeparatedStringBuilder builder = new SeparatedStringBuilder(",");
		for (int i = 0; i < size; i++) {
			builder.add("?");
		}
		return builder.toString();
	}

	static boolean isRowNumber(final BindParameter param) {
		return SqlParameterCollection.ROW_NO.equals(param.getName());
	}

	static BindParameter createRowNo(final Row row) {
		final BindParameter dbParameter = new BindParameter();
		dbParameter.setName(SqlParameterCollection.ROW_NO);
		dbParameter.setValue(SchemaUtils.getInternalRowId(row));
		dbParameter.setDataType(DataType.BIGINT);
		return dbParameter;
	}

	private static Table getTableFromContext(final Object context) {
		if (context instanceof Table table) {
			return table;
		} else if (context instanceof RowCollection rows) {
			return rows.getParent();
		} else if (context instanceof Row row) {
			if (row.getParent() != null) {
				return row.getParent().getParent();
			}
		} else if (context instanceof List<?> list) {
			if (list.isEmpty()) {
				return null;
			}
			final Object obj = CommonUtils.first(list);
			if (obj instanceof Row row && row.getParent() != null) {
				return row.getParent().getParent();
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static List<Row> getRowListFromContext(final Object context) {
		if (context instanceof RowCollection rows) {
			return rows;
		} else if (context instanceof Table table) {
			return table.getRows();
		} else if (context instanceof Row row) {
			final List<Row> rows = CommonUtils.list(1);
			rows.add(row);
			return rows;
		} else if (context instanceof TableRelation tableRelation) {
			if (!tableRelation.getRows().isEmpty()) {
				return tableRelation.getRows();
			}
			return tableRelation.getTable().getRows();
		} else if (context instanceof List<?> list) {
			if (list.isEmpty()) {
				return new Table().getRows();
			}
			final Object obj = CommonUtils.first(list);
			if (obj instanceof Row) {
				return (List<Row>) list;
			}
		}
		return null;
	}
}
