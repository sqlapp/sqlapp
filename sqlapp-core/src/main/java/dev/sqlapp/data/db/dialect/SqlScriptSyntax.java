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

package dev.sqlapp.data.db.dialect;

import java.util.Collection;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult;
import dev.sqlapp.data.db.dialect.util.SqlTerminator;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.util.CommonUtils;

/**
 * SQL script rules of a dialect: how a script is split into statements, the
 * statement terminator, delimiter switching for statements that contain
 * {@code ';'}, and rendering statements back into a script.
 * <p>
 * A dialect creates its rules in {@link Dialect#createSqlScriptSyntax()}. The
 * common case only supplies the dialect's splitter; a dialect that switches
 * delimiters or renders scripts differently subclasses this class.
 * </p>
 */
public class SqlScriptSyntax {

	private final Dialect dialect;

	private final Supplier<? extends SqlSplitter> splitterFactory;

	/**
	 * Rules with the shared {@link SqlSplitter}.
	 *
	 * @param dialect dialect of the scripts
	 */
	public SqlScriptSyntax(final Dialect dialect) {
		this(dialect, () -> new SqlSplitter(dialect));
	}

	/**
	 * @param dialect         dialect of the scripts
	 * @param splitterFactory creates a new splitter for each script
	 */
	public SqlScriptSyntax(final Dialect dialect, final Supplier<? extends SqlSplitter> splitterFactory) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
		this.splitterFactory = Objects.requireNonNull(splitterFactory, "splitterFactory");
	}

	/**
	 * @return dialect of the scripts
	 */
	protected Dialect getDialect() {
		return dialect;
	}

	/**
	 * @return a new splitter; splitters keep state and are not shared
	 */
	public SqlSplitter createSqlSplitter() {
		return splitterFactory.get();
	}

	/**
	 * Sets the terminator of one statement and, when the dialect switches
	 * delimiters, the statements that switch to it and back. The default keeps
	 * {@code ';'}.
	 *
	 * @param sql           statement
	 * @param sqlTerminator terminator to set
	 */
	public void setChangeAndResetSqlDelimiter(final String sql, final SqlTerminator sqlTerminator) {
	}

	/**
	 * Creates the terminator of one statement.
	 *
	 * @param sql statement
	 * @return terminator
	 */
	public SqlTerminator createSqlDelimiter(final String sql) {
		final SqlTerminator sqlTerminator = new SqlTerminator();
		setChangeAndResetSqlDelimiter(sql, sqlTerminator);
		return sqlTerminator;
	}

	/**
	 * Chooses the first candidate that does not occur in the statement; when all
	 * occur, repeats candidates until the result does not occur.
	 *
	 * @param sql        statement
	 * @param delimiters candidates in preference order
	 * @return delimiter
	 */
	protected static String getDelimiter(final String sql, final String[] delimiters) {
		for (int i = 0; i < delimiters.length; i++) {
			final String del = delimiters[i];
			if (!sql.contains(del)) {
				return del;
			}
		}
		int len = 2;
		while (true) {
			final StringBuilder builder = new StringBuilder(len);
			for (int i = 0; i < delimiters.length; i++) {
				for (int j = 0; j < len; j++) {
					builder.append(delimiters[i]);
				}
				final String del = builder.toString();
				if (!sql.contains(del)) {
					return del;
				}
			}
			len++;
		}
	}

	/**
	 * Renders split statements as a script.
	 *
	 * @param results split statements
	 * @return script
	 */
	public String toText(final Collection<SplitResult> results) {
		return toText(results, result -> result.getTextType() != null && result.getTextType().isComment(),
				SplitResult::getText);
	}

	/**
	 * Renders SQL operations as a script.
	 *
	 * @param results operations
	 * @return script
	 */
	public String toTextFromSqlOperation(final Collection<SqlOperation> results) {
		return toText(results, result -> result.getSqlType() != null && result.getSqlType().isComment(),
				SqlOperation::getSqlText);
	}

	/**
	 * Renders statements as a script that this dialect's splitter can split again:
	 * an optional delimiter switch, the statement, its terminator (';' unless the
	 * dialect switches delimiters) and an optional delimiter reset. Comments and
	 * blank text are written as they are.
	 */
	private <X> String toText(final Collection<X> sqls, final Predicate<X> commentPredicate,
			final Function<X, String> sqlTextFunc) {
		final StringBuilder builder = new StringBuilder();
		if (sqls == null) {
			return "";
		}
		for (final X result : sqls) {
			if (result == null) {
				continue;
			}
			final String sqlText = sqlTextFunc.apply(result);
			if (sqlText == null) {
				continue;
			}
			if (commentPredicate.test(result) || CommonUtils.isBlank(sqlText)) {
				builder.append(sqlText).append('\n');
				continue;
			}
			final SqlTerminator sqlTerminator = createSqlDelimiter(sqlText);
			final String start = sqlTerminator.getStartStatementTerminator();
			final String terminator = CommonUtils.isBlank(sqlTerminator.getTerminator()) ? ";"
					: sqlTerminator.getTerminator().strip();
			final String end = sqlTerminator.getEndStatementTerminator();
			final String statement = sqlText.stripTrailing();
			if (!CommonUtils.isBlank(start)) {
				builder.append(start).append('\n');
			}
			builder.append(statement).append('\n');
			if (!(";".equals(terminator) && statement.endsWith(";"))) {
				builder.append(terminator).append('\n');
			}
			if (!CommonUtils.isBlank(end) && !end.strip().equals(terminator)) {
				builder.append(end).append('\n');
			}
		}
		return builder.toString();
	}
}
