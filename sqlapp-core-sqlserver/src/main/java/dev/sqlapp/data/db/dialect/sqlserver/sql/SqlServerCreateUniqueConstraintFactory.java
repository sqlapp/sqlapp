/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateUniqueConstraintFactory;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Preserves explicit rowstore clustering, including keys beside a columnstore.
 */
public final class SqlServerCreateUniqueConstraintFactory
		extends AbstractCreateUniqueConstraintFactory<SqlServerSqlBuilder> {
	@Override
	protected void addOption(UniqueConstraint constraint, SqlServerSqlBuilder builder) {
		if (constraint.getIndexType() == IndexType.Clustered)
			builder.clustered();
		else if (constraint.getIndexType() == IndexType.BTree)
			builder.nonclustered();
		else if (constraint.getIndexType() != null)
			throw new IllegalArgumentException(
					"SQL Server unique constraints require a rowstore index: " + constraint.getName());
	}

	@Override
	protected void addAfter(UniqueConstraint constraint, SqlServerSqlBuilder builder) {
		if (constraint.getFillFactor() == null)
			return;
		// The form without parentheses is the only one of SQL Server 2000.
		boolean legacy = getDialect().compareTo(SqlServerDialectResolver.getInstance().getDialect(9, 0)) < 0;
		builder.with().space()._add(legacy ? "FILLFACTOR = " : "(FILLFACTOR = ")._add(constraint.getFillFactor());
		if (!legacy)
			builder._add(")");
	}
}
