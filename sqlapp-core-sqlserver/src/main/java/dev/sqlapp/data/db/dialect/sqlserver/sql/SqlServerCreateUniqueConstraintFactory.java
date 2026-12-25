/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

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
}
