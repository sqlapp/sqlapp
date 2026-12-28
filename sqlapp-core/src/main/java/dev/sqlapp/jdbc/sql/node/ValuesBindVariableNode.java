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

import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnCollection;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.BindParameterHolder;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SeparatedStringBuilder;

/**
 * VALUES 句で利用する複数のバインド変数のノード
 * <p>
 * Without explicit bind directives, the body is sample SQL and all table
 * columns are bound from each source row. Use explicit bind directives to
 * select individual columns.
 *
 * @author satoh
 */
public class ValuesBindVariableNode extends NeedsEndNode {

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		this.expression = expression;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		addValues(sqlParameters, context, state);
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		boolean hasExplicitChild = false;
		final List<Node> children = getChildNodes();
		for (int i = 0; i < children.size(); i++) {
			final Node child = children.get(i);
			if (child instanceof CommentNode) {
				hasExplicitChild = true;
				child.collectParameters(loopLocals, out);
			}
		}
		if (!hasExplicitChild) {
			// Binds all columns of the runtime Table dynamically.
			out.add(ParameterDefinition.unknown());
		}
	}

	private static final String UNION_ALL = "UNION ALL";

	private void addValues(final SqlParameterCollection sqlParameters, final Object context,
			final EvaluationState state) {
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final boolean supportsValues = supportsValues(dialect);
		final List<Row> rows = ContextSchemaLookup.getRowList(context);
		if (rows == null || rows.isEmpty()) {
			throw new IllegalArgumentException("VALUES requires at least one source row");
		}
		final int size = rows.size();
		final boolean hasRowNo = ContextSchemaLookup.hasRowNo(rows);
		final BindParameterHolder holder = new BindParameterHolder(size);
		// Evaluate the row template once per row; the first result decides the form.
		final SqlParameterCollection firstRowParameters = evalRow(rows.get(0), sqlParameters, state);
		final boolean useRowTemplate = firstRowParameters.getParameterSize() > 0;
		final ColumnCollection columns = useRowTemplate ? null : getTableColumns(sqlParameters);
		final String questionText = useRowTemplate ? null
				: ContextSchemaLookup.getQuestionText(hasRowNo ? columns.size() + 1 : columns.size());
		if (supportsValues) {
			final SeparatedStringBuilder builder = new SeparatedStringBuilder("\n, ");
			builder.setStart("\n" + this.getExpression() + "\n  ");
			if (useRowTemplate) {
				for (int i = 0; i < size; i++) {
					final SqlParameterCollection rowParameters = i == 0 ? firstRowParameters
							: evalRow(rows.get(i), sqlParameters, state);
					builder.add(rowParameters.getSql().trim());
					rowParameters.getBindParameters()
							.forEach(parameter -> parameter.stream().forEach(holder.getBindParameters()::add));
				}
			} else {
				builder.setOpenQuate("(").setCloseQuate(")");
				for (final Row row : rows) {
					if (hasRowNo) {
						holder.getBindParameters().add(ContextSchemaLookup.createRowNo(row));
					}
					for (final Column column : columns) {
						final BindParameter parameter = new BindParameter();
						parameter.setColumn(column);
						parameter.setValue(row.get(column));
						holder.getBindParameters().add(parameter);
					}
					builder.add(questionText);
				}
			}
			sqlParameters.addSql(builder.toString());
		} else {
			final String dummyTable = getDummyTableName(dialect);
			final SeparatedStringBuilder builder = new SeparatedStringBuilder("\n" + UNION_ALL + "\n");
			builder.setStart("\n");
			if (useRowTemplate) {
				for (int i = 0; i < size; i++) {
					final SqlParameterCollection rowParameters = i == 0 ? firstRowParameters
							: evalRow(rows.get(i), sqlParameters, state);
					builder.add(createSelectText(unwrapRowExpression(rowParameters.getSql()), dummyTable));
					rowParameters.getBindParameters()
							.forEach(parameter -> parameter.stream().forEach(holder.getBindParameters()::add));
				}
			} else {
				for (int i = 0; i < size; i++) {
					final Row row = rows.get(i);
					if (hasRowNo) {
						holder.getBindParameters().add(ContextSchemaLookup.createRowNo(row));
					}
					for (final Column column : columns) {
						final BindParameter dbParameter = new BindParameter();
						dbParameter.setName("row(" + column.getName() + ")");
						dbParameter.setValue(row.get(column));
						dbParameter.setDataType(column.getDataType());
						dbParameter.setColumn(column);
						holder.getBindParameters().add(dbParameter);
					}
					builder.add(createSelectText(questionText, dummyTable));
				}
			}
			sqlParameters.addSql(builder.toString());
		}
		sqlParameters.add(holder);
	}

	private SqlParameterCollection evalRow(final Row row, final SqlParameterCollection sqlParameters,
			final EvaluationState state) {
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final SqlParameterCollection rowParameters = new SqlParameterCollection(dialect);
		rowParameters.setTable(sqlParameters.getTable());
		rowParameters.shareSqlSignature(sqlParameters);
		state.enterRowScope();
		try {
			super.evalChildren(row, rowParameters, state);
		} finally {
			state.exitRowScope();
		}
		return rowParameters;
	}

	private ColumnCollection getTableColumns(final SqlParameterCollection sqlParameters) {
		if (sqlParameters.getTable() == null) {
			throw new IllegalArgumentException("VALUES without a row template requires a table");
		}
		return sqlParameters.getTable().getColumns();
	}

	private String unwrapRowExpression(final String sql) {
		final String text = sql.trim();
		if (text.length() >= 2 && text.charAt(0) == '(' && text.charAt(text.length() - 1) == ')') {
			return text.substring(1, text.length() - 1).trim();
		}
		return text;
	}

	private String createSelectText(final String questionText, final String dummyTable) {
		if (CommonUtils.isEmpty(dummyTable)) {
			return "SELECT " + questionText;
		}
		return "SELECT " + questionText + " FROM " + dummyTable;
	}

	private String getDummyTableName(final Dialect dialect) {
		if (dialect == null) {
			return "";
		}
		return dialect.getSelectDummyTableName() != null ? dialect.getSelectDummyTableName() : "";
	}

	private boolean supportsValues(final Dialect dialect) {
		if (dialect == null) {
			return false;
		}
		return dialect.supportsValues();
	}

	@Override
	protected boolean evalChildren(final Object context, final SqlParameterCollection sqlParameters,
			final EvaluationState state) {
		return true;
	}
}
