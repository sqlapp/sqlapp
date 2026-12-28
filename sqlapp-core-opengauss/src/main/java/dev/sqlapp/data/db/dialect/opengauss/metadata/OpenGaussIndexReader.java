/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresIndexReader;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads openGauss indexes. An index of a partitioned table is either LOCAL,
 * with one index partition per table partition, or GLOBAL. The kind is kept in
 * {@link #PARTITIONING_SPECIFIC}: {@code GLOBAL}, or the
 * {@code LOCAL(PARTITION ...)} clause that names the index partitions. The
 * hidden {@code tableoid} key of a GLOBAL index is not a model column.
 */
public class OpenGaussIndexReader extends PostgresIndexReader {
	/** {@code GLOBAL} or {@code LOCAL(PARTITION ...)} for a partitioned table. */
	public static final String PARTITIONING_SPECIFIC = "opengauss.indexPartitioning";

	private static final String GLOBAL = " GLOBAL";

	public OpenGaussIndexReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void readDefinition(final Index index, final String definition) {
		if (definition == null) {
			return;
		}
		if (definition.endsWith(GLOBAL)) {
			index.getSpecifics().put(PARTITIONING_SPECIFIC, "GLOBAL");
			return;
		}
		final String local = localClause(definition);
		if (local != null) {
			index.getSpecifics().put(PARTITIONING_SPECIFIC, local);
		}
	}

	/**
	 * The {@code LOCAL(...)} clause after the key list of
	 * {@code pg_get_indexdef}, or null.
	 *
	 * @param definition the index definition
	 * @return the clause
	 */
	static String localClause(final String definition) {
		final int keys = definition.indexOf('(');
		if (keys < 0) {
			return null;
		}
		final int keysEnd = closing(definition, keys);
		if (keysEnd < 0) {
			return null;
		}
		final String rest = definition.substring(keysEnd + 1).stripLeading();
		if (!rest.regionMatches(true, 0, "LOCAL", 0, 5)) {
			return null;
		}
		final int open = rest.indexOf('(');
		if (open < 0 || !rest.substring(5, open).isBlank()) {
			return "LOCAL";
		}
		final int close = closing(rest, open);
		if (close < 0) {
			throw new IllegalStateException("Unbalanced LOCAL clause in index definition: " + definition);
		}
		return "LOCAL" + rest.substring(open, close + 1);
	}

	/** The index of the parenthesis closing the one at {@code open}, skipping quotes. */
	private static int closing(final String text, final int open) {
		int depth = 0;
		char quote = 0;
		for (int i = open; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					quote = 0;
				}
			} else if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(') {
				depth++;
			} else if (c == ')' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("indexes.sql");
	}
}
