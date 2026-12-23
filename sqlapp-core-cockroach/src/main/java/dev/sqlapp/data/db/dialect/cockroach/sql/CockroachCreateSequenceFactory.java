/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.sql;

import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateSequenceFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.Sequence;

public class CockroachCreateSequenceFactory extends PostgresCreateSequenceFactory {
	@Override
	protected void addCreateObject(Sequence sequence, PostgresSqlBuilder builder) {
		if (sequence.getDefinition() != null && !sequence.getDefinition().isEmpty())
			builder._add(sequence.getDefinition());
		else
			super.addCreateObject(sequence, builder);
	}
}
