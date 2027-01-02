/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSequenceNextValuesFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * Fetches many values with one {@code EXECUTE BLOCK}. A recursive query, as on other
 * databases, ends at 1024 levels on Firebird.
 */
public class Firebird20SequenceNextValuesFactory extends AbstractSequenceNextValuesFactory<FirebirdSqlBuilder> {
	@Override
	protected void addSequenceNextValues(final Sequence sequence, final FirebirdSqlBuilder builder) {
		if (sequence.getName() == null || sequence.getName().isBlank()) {
			throw new IllegalArgumentException("SEQUENCE_NEXT_VALUES requires a sequence name.");
		}
		builder._add("EXECUTE BLOCK (requested INTEGER = ")
				._add(getColumnParameterExpression(getCountParameterName(sequence), "1"))
				._add(") RETURNS (next_value BIGINT) AS BEGIN WHILE (requested > 0) DO BEGIN next_value = NEXT VALUE FOR ")
				._add(getDialect().quoteIdentifier(sequence.getName()))
				._add("; requested = requested - 1; SUSPEND; END END");
	}
}
