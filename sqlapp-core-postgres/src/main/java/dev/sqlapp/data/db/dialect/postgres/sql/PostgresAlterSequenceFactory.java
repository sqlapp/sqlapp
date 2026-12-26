/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.StandardAlterSequenceFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * PostgreSQL ALTER SEQUENCE: CACHE has no NO form and comments use COMMENT ON.
 */
public class PostgresAlterSequenceFactory extends StandardAlterSequenceFactory<PostgresSqlBuilder> {
	/** No cache (0) and the database default (null) are both CACHE 1. */
	@Override
	protected void addCache(final Sequence sequence, final PostgresSqlBuilder builder) {
		builder.space()._add("CACHE ")._add(PostgresCreateSequenceFactory.cacheClauseSize(sequence));
	}

	@Override
	protected void addRemarks(final Sequence sequence, final List<SqlOperation> result) {
		final PostgresSqlBuilder builder = createSqlBuilder(getDialect());
		builder.comment().on().sequence().space().name(sequence, getOptions().isDecorateSchemaName()).is();
		if (sequence.getRemarks() == null) {
			builder.space()._add("NULL");
		} else {
			builder.sqlChar(sequence.getRemarks());
		}
		addSql(result, builder, SqlType.SET_COMMENT, sequence);
	}
}
