/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.Locale;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateUniqueConstraintFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * MySQL PRIMARY KEY and UNIQUE constraints with the TiDB clustering of the
 * primary key.
 */
public class TiDbCreateUniqueConstraintFactory extends MySqlCreateUniqueConstraintFactory {
	/**
	 * Omits the name of a primary key. TiDB rejects the name {@code PRIMARY}
	 * that MySQL reports for every primary key and, like MySQL, discards any
	 * other name, so omitting it changes nothing on the server.
	 */
	@Override
	protected void addConstraintName(final UniqueConstraint obj, final MySqlSqlBuilder builder) {
		if (!obj.isPrimaryKey()) {
			super.addConstraintName(obj, builder);
		}
	}

	@Override
	protected void addAfter(final UniqueConstraint obj, final MySqlSqlBuilder builder) {
		super.addAfter(obj, builder);
		final String clustered = clustered(obj);
		if (clustered != null) {
			builder.space()._add(clustered);
		}
	}

	/**
	 * @param constraint constraint
	 * @return {@code CLUSTERED}, {@code NONCLUSTERED}, or {@code null} for the
	 *         server default
	 */
	static String clustered(final UniqueConstraint constraint) {
		final String value = constraint.getSpecifics().get(TiDB.CLUSTERED);
		if (value == null) {
			return null;
		}
		final String normalized = value.trim().toUpperCase(Locale.ROOT);
		if (!normalized.equals("CLUSTERED") && !normalized.equals("NONCLUSTERED")) {
			throw new IllegalArgumentException("Invalid TiDB " + TiDB.CLUSTERED + " '" + value + "' of constraint "
					+ constraint.getName() + "; expected CLUSTERED or NONCLUSTERED");
		}
		if (!constraint.isPrimaryKey()) {
			throw new IllegalArgumentException(
					"TiDB " + TiDB.CLUSTERED + " applies only to a primary key: " + constraint.getName());
		}
		return normalized;
	}
}
