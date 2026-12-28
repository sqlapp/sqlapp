/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83ColumnReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads openGauss tables. Every openGauss table carries storage options such
 * as {@code orientation=row,compression=no}, and a partitioned table keeps its
 * partitions in {@code pg_partition} instead of child tables. Both are kept in
 * table specifics so that CREATE TABLE can recreate them:
 * <ul>
 * <li>{@link #STORAGE_OPTIONS_SPECIFIC}: the {@code reloptions} entries,
 * comma-separated, as {@code key=value}</li>
 * <li>{@link #PARTITION_CLAUSE_SPECIFIC}: the {@code PARTITION BY ...} clause
 * as {@code pg_get_tabledef} prints it, partitions included</li>
 * </ul>
 * The partition clause comes from the same set-based query as the tables.
 */
public class OpenGaussTableReader extends PostgresTableReader {
	/** The table {@code reloptions}, comma-separated {@code key=value} entries. */
	public static final String STORAGE_OPTIONS_SPECIFIC = "opengauss.storageOptions";
	/** The {@code PARTITION BY ...} clause of a partitioned table. */
	public static final String PARTITION_CLAUSE_SPECIFIC = "opengauss.partitionClause";

	public OpenGaussTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(final ExResultSet rs) throws SQLException {
		final Table table = super.createTable(rs);
		table.setTableSpaceName(getString(rs, "spcname"));
		table.setUnlogged("u".equalsIgnoreCase(getString(rs, "relpersistence")));
		final List<String> options = parseTextArray(getString(rs, "storage_options"));
		for (final String option : options) {
			if (option.indexOf(',') >= 0) {
				throw new IllegalStateException("Cannot keep the storage option " + option + " of "
						+ table.getSchemaName() + "." + table.getName() + ": it contains a comma.");
			}
		}
		if (!options.isEmpty()) {
			table.getSpecifics().put(STORAGE_OPTIONS_SPECIFIC, String.join(",", options));
		}
		final String partitionType = getString(rs, "parttype");
		if (partitionType != null && !"n".equals(partitionType)) {
			final String definition = getString(rs, "table_definition");
			final String clause = partitionClause(definition);
			if (clause == null) {
				throw new IllegalStateException("Cannot read the partition clause of " + table.getSchemaName() + "."
						+ table.getName() + " from pg_get_tabledef: " + definition);
			}
			table.getSpecifics().put(PARTITION_CLAUSE_SPECIFIC, clause);
		}
		return table;
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tables.sql");
	}

	@Override
	protected IndexReader newIndexReader() {
		return new OpenGaussIndexReader(this.getDialect());
	}

	@Override
	protected ColumnReader newColumnReader() {
		if (getDialect() instanceof OpenGaussB) {
			return new OpenGaussBColumnReader(this.getDialect());
		}
		return new Postgres83ColumnReader(this.getDialect()) {
		};
	}

	/**
	 * Extracts the {@code PARTITION BY} clause from the CREATE TABLE statement of
	 * {@code pg_get_tabledef}, up to the end of that statement and without its
	 * semicolon. The clause starts a line; column definitions are indented.
	 *
	 * @param definition the {@code pg_get_tabledef} output
	 * @return the clause, or null when there is none
	 */
	static String partitionClause(final String definition) {
		if (definition == null) {
			return null;
		}
		final int create = definition.indexOf("CREATE ");
		if (create < 0) {
			return null;
		}
		final int start = lineStart(definition, "PARTITION BY ", create);
		if (start < 0) {
			return null;
		}
		final int end = statementEnd(definition, start);
		return definition.substring(start, end).strip();
	}

	private static int lineStart(final String text, final String token, final int from) {
		int index = text.indexOf("\n" + token, from);
		return index < 0 ? -1 : index + 1;
	}

	/** The index of the semicolon ending the statement, skipping quoted text. */
	private static int statementEnd(final String text, final int from) {
		char quote = 0;
		for (int i = from; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
						i++;
					} else {
						quote = 0;
					}
				}
			} else if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == ';') {
				return i;
			}
		}
		return text.length();
	}

	/**
	 * Parses the text form of a one-dimensional {@code text[]}, for example
	 * {@code {orientation=row,"a=b c"}}.
	 *
	 * @param value the array text, or null
	 * @return the elements
	 */
	static List<String> parseTextArray(final String value) {
		final List<String> result = new ArrayList<>();
		if (value == null || value.isBlank()) {
			return result;
		}
		final String text = value.strip();
		if (text.length() < 2 || text.charAt(0) != '{' || text.charAt(text.length() - 1) != '}') {
			throw new IllegalArgumentException("Not a text array: " + value);
		}
		final StringBuilder element = new StringBuilder();
		boolean quoted = false;
		boolean any = false;
		for (int i = 1; i < text.length() - 1; i++) {
			final char c = text.charAt(i);
			if (quoted) {
				if (c == '\\' && i + 1 < text.length() - 1) {
					element.append(text.charAt(++i));
				} else if (c == '"') {
					quoted = false;
				} else {
					element.append(c);
				}
			} else if (c == '"') {
				quoted = true;
				any = true;
			} else if (c == ',') {
				result.add(element.toString());
				element.setLength(0);
				any = false;
			} else {
				element.append(c);
				any = true;
			}
		}
		if (any || element.length() > 0 || !result.isEmpty()) {
			result.add(element.toString());
		}
		return result;
	}
}
