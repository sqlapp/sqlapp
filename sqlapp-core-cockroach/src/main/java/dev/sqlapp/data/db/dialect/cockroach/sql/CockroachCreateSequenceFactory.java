/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateSequenceFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

public class CockroachCreateSequenceFactory extends PostgresCreateSequenceFactory {
	@Override
	protected void addCreateObject(Sequence sequence, PostgresSqlBuilder builder) {
		if (sequence.getDefinition() != null && !sequence.getDefinition().isEmpty())
			builder._add(sequence.getDefinition());
		else
			super.addCreateObject(sequence, builder);
	}

	/**
	 * The definition holds the original START, so a different next value is applied
	 * with a restart.
	 */
	@Override
	protected void addOtherDefinitions(Sequence sequence, List<SqlOperation> result) {
		super.addOtherDefinitions(sequence, result);
		if (sequence.getDefinition() == null || sequence.getDefinition().isEmpty() || sequence.getLastValue() == null
				|| sequence.getLastValue().equals(sequence.getStartValue()))
			return;
		addSql(result, createSqlBuilder().alter().sequence().space().name(sequence, true)._add(" RESTART WITH ")
				._add(sequence.getLastValue()), SqlType.ALTER, sequence);
	}
}
