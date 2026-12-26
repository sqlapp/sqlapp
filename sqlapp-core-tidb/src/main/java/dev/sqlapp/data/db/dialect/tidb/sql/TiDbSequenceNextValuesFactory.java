/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSequenceNextValuesFactory;
import dev.sqlapp.data.schemas.Sequence;

/** Reads actual sequence values in bounded batches, without assuming contiguous allocations. */
public final class TiDbSequenceNextValuesFactory extends AbstractSequenceNextValuesFactory<MySqlSqlBuilder> {
	@Override
	protected void addSequenceNextValues(Sequence sequence, MySqlSqlBuilder builder) {
		builder._add("WITH RECURSIVE SEQ_N(n, max_n) AS (SELECT 1, CAST(")
				._add(getColumnParameterExpression(getCountParameterName(sequence), "1"))
				._add(" AS SIGNED) UNION ALL SELECT n + 1, max_n FROM SEQ_N WHERE n < max_n)\n")
				._add("SELECT NEXT VALUE FOR ").name(sequence)
				._add(" FROM SEQ_N WHERE max_n > 0 ORDER BY n");
	}
}
