/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSequenceNextValuesFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * Fetches OceanBase MySQL-mode sequence values in bounded batches using a
 * recursive CTE and {@code seq.NEXTVAL}.
 */
public final class OceanBaseMySqlSequenceNextValuesFactory extends AbstractSequenceNextValuesFactory<MySqlSqlBuilder> {
	/** Creates the factory. */
	public OceanBaseMySqlSequenceNextValuesFactory() {
	}

	@Override
	protected void addSequenceNextValues(final Sequence sequence, final MySqlSqlBuilder builder) {
		builder._add("WITH RECURSIVE SEQ_N(n, max_n) AS (SELECT 1, CAST(")
				._add(getColumnParameterExpression(getCountParameterName(sequence), "1"))
				._add(" AS SIGNED) UNION ALL SELECT n + 1, max_n FROM SEQ_N WHERE n < max_n)\n")
				._add("SELECT ").name(sequence)._add(".NEXTVAL")
				._add(" FROM SEQ_N WHERE max_n > 0");
	}
}
