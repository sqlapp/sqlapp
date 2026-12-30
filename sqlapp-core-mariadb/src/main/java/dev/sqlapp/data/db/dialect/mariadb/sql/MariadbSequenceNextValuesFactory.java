/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSequenceNextValuesFactory;
import dev.sqlapp.data.schemas.Sequence;

/** Reads actual values without a recursive CTE or the SEQUENCE row-generator engine. */
public final class MariadbSequenceNextValuesFactory extends AbstractSequenceNextValuesFactory<MySqlSqlBuilder> {
	@Override
	protected void addSequenceNextValues(final Sequence sequence, final MySqlSqlBuilder builder) {
		final String name = identifier(sequence.getName(), "sequence name");
		final String schema = sequence.getSchemaName();
		final String target = schema == null ? name : identifier(schema, "schema name") + "." + name;
		builder._add("WITH SEQ_N_DIGIT(n) AS (SELECT 0");
		for (int i=1; i<10; i++) builder._add(" UNION ALL SELECT ")._add(i);
		builder._add("),\nSEQ_N_COUNT(max_n) AS (SELECT CAST(")
				._add(getColumnParameterExpression(getCountParameterName(sequence), "1"))._add(" AS SIGNED))\n")
				._add("SELECT NEXT VALUE FOR ")._add(target)._add("\nFROM (SELECT ");
		// High digits first, with a bound at each join, avoid materializing a huge grid.
		// Ten decimal digits cover every positive Java int request. STRAIGHT_JOIN keeps
		// the pruning order; neither session recursion settings nor persistent tables are needed.
		final var prefix = new StringBuilder();
		final var joins = new StringBuilder();
		for (int digit=9; digit>=0; digit--) {
			if (!prefix.isEmpty()) prefix.append(" + ");
			prefix.append("d").append(digit).append(".n * ").append(powerOfTen(digit));
			joins.append("\nSTRAIGHT_JOIN SEQ_N_DIGIT d").append(digit).append(" ON (")
					.append(prefix).append(") < c.max_n");
		}
		// LIMIT prevents derived-table merging: row ordering must finish BEFORE
		// NEXT VALUE is evaluated, not merely sort already-assigned sequence values.
		builder._add(prefix.toString())._add(" AS n\nFROM SEQ_N_COUNT c")._add(joins.toString())
				._add("\nORDER BY n LIMIT 18446744073709551615) SEQ_N\nORDER BY SEQ_N.n");
	}

	private static long powerOfTen(final int exponent) {
		long value = 1;
		for (int i=0; i<exponent; i++) value *= 10;
		return value;
	}

	private String identifier(final String value, final String field) {
		if (value == null || value.isBlank() || value.indexOf('\0') >= 0)
			throw new IllegalArgumentException("MariaDB sequence batch requires a nonblank " + field + " without NUL");
		return getDialect().quoteIdentifier(value);
	}
}
