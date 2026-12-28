/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83ColumnReader;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads the columns of an openGauss {@code B} database. dolphin keeps the
 * MySQL column attributes in its own form, which this reader turns back into
 * the MySQL syntax:
 * <ul>
 * <li>an {@code AUTO_INCREMENT} column has the default {@code AUTO_INCREMENT};
 * it is read as an identity column without a default;</li>
 * <li>{@code CURRENT_TIMESTAMP} and {@code NOW()} are kept as
 * {@code b_db_statement_start_timestamp(n)}, read as
 * {@code CURRENT_TIMESTAMP};</li>
 * <li>{@code ON UPDATE} is kept in {@code pg_attrdef.adbin_on_update};</li>
 * <li>{@code ENUM} and {@code SET} columns have generated types, read as the
 * {@code ENUM(...)} or {@code SET(...)} that created them; their defaults are
 * read without the cast to that type.</li>
 * </ul>
 */
public class OpenGaussBColumnReader extends Postgres83ColumnReader {
	private static final String AUTO_INCREMENT = "AUTO_INCREMENT";
	private static final Pattern STATEMENT_TIMESTAMP = Pattern
			.compile("b_db_statement_start_timestamp\\(\\s*(\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE);

	public OpenGaussBColumnReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("columnsB.sql");
	}

	@Override
	protected Column createColumn(final ExResultSet rs) throws SQLException {
		final Column column = super.createColumn(rs);
		if (AUTO_INCREMENT.equalsIgnoreCase(column.getDefaultValue())) {
			column.setDefaultValue(null);
			column.setIdentity(true);
		} else {
			column.setDefaultValue(withoutGeneratedTypeCast(column, currentTimestamp(column.getDefaultValue())));
		}
		final String onUpdate = getString(rs, "on_update");
		if (onUpdate != null && !onUpdate.isEmpty()) {
			column.setOnUpdate(currentTimestamp(onUpdate));
		}
		return column;
	}

	/**
	 * The default of an ENUM or SET column is cast to the type dolphin created
	 * for the column, which a new column gets under another name.
	 *
	 * @param column     the column
	 * @param expression its default
	 * @return the default without that cast
	 */
	static String withoutGeneratedTypeCast(final Column column, final String expression) {
		if (expression == null || column.getDataType() == null
				|| column.getDataType() != DataType.ENUM && column.getDataType() != DataType.SET) {
			return expression;
		}
		final int cast = expression.lastIndexOf("::");
		if (cast < 0 || expression.indexOf('\'', cast) >= 0) {
			return expression;
		}
		return expression.substring(0, cast);
	}

	/**
	 * @param expression a default or ON UPDATE expression read from dolphin
	 * @return the expression with {@code CURRENT_TIMESTAMP} for the statement
	 *         timestamp function dolphin stores
	 */
	static String currentTimestamp(final String expression) {
		if (expression == null) {
			return null;
		}
		final Matcher matcher = STATEMENT_TIMESTAMP.matcher(expression);
		final StringBuilder out = new StringBuilder();
		while (matcher.find()) {
			final String precision = matcher.group(1);
			matcher.appendReplacement(out,
					"0".equals(precision) ? "CURRENT_TIMESTAMP" : "CURRENT_TIMESTAMP(" + precision + ")");
		}
		matcher.appendTail(out);
		return out.toString();
	}
}
