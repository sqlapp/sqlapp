/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussIndexReader;
import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateIndexFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * openGauss CREATE INDEX: adds {@code LOCAL}/{@code GLOBAL} from
 * {@link OpenGaussIndexReader#PARTITIONING_SPECIFIC} and {@code INCLUDE}, in the
 * order openGauss requires after the key list.
 */
public class OpenGaussCreateIndexFactory extends PostgresCreateIndexFactory {
	@Override
	protected void addObjectDetailAfter(final Index obj, final Table table, final PostgresSqlBuilder builder) {
		final String partitioning = obj.getSpecifics().get(OpenGaussIndexReader.PARTITIONING_SPECIFIC);
		if (!CommonUtils.isEmpty(partitioning)) {
			final String clause = partitioning.strip();
			if (!clause.equalsIgnoreCase("GLOBAL") && !clause.regionMatches(true, 0, "LOCAL", 0, 5)) {
				throw new IllegalArgumentException("Invalid " + OpenGaussIndexReader.PARTITIONING_SPECIFIC + " of "
						+ obj.getName() + ": " + clause + ". Expected GLOBAL or LOCAL[(PARTITION ...)].");
			}
			if (!CommonUtils.isEmpty(obj.getWhere())) {
				throw new IllegalArgumentException(
						"openGauss does not support a WHERE clause on a partitioned index: " + obj.getName());
			}
			builder.space()._add(clause);
		}
		super.addObjectDetailAfter(obj, table, builder);
	}

	/**
	 * openGauss accepts INCLUDE; the server rejects it for access methods other
	 * than ubtree.
	 */
	@Override
	public boolean handlesIncludes(final Index index) {
		return true;
	}

	@Override
	protected void addIncludes(final Index obj, final Table table, final PostgresSqlBuilder builder) {
		if (obj.getIncludedColumns().isEmpty()) {
			return;
		}
		builder.lineBreak().include().space().brackets(() -> {
			builder.space();
			builder.names(obj.getIncludedColumns());
			builder.space();
		});
	}
}
