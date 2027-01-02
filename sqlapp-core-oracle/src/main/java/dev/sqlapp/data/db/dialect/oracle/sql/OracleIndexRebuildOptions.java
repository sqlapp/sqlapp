/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.Objects;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.Oracle11g;
import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.UniqueConstraint;

final class OracleIndexRebuildOptions {
	private OracleIndexRebuildOptions() {
	}

	static boolean physicalChange(Index before, Index after) {
		return !Objects.equals(before.getTableSpaceName(), after.getTableSpaceName())
				|| fillFactorChange(before, after) || compressionChange(before, after);
	}

	static boolean fillFactorChange(Index before, Index after) {
		return !Objects.equals(before.getFillFactor(), after.getFillFactor());
	}

	/** Oracle configures the free space; an index without a value uses PCTFREE 10. */
	static void percentFree(Integer fillFactor, OracleSqlBuilder builder) {
		builder.space()._add("PCTFREE")._add(" ")._add(fillFactor == null ? 10 : 100 - fillFactor);
	}

	static boolean compressionChange(Index before, Index after) {
		return before.isCompression() != after.isCompression()
				|| !Objects.equals(before.getCompressionType(), after.getCompressionType())
				|| !Objects.equals(before.getSpecifics().get("oracle.index.prefixLength"),
						after.getSpecifics().get("oracle.index.prefixLength"));
	}

	static void tablespace(String target, OracleSqlBuilder builder) {
		if (target == null || target.isBlank())
			throw new IllegalArgumentException("Moving an index requires an explicit target tablespace");
		builder.space()._add("TABLESPACE").space().name(target);
	}

	static void compression(Index target, Dialect dialect, OracleSqlBuilder builder) {
		OracleIndexCompression.add(target, dialect, builder);
		if (!target.isCompression())
			builder.space()._add("NOCOMPRESS");
	}

	static void online(Index index, Dialect dialect, boolean requested, boolean subpartition, boolean localHash,
			OracleSqlBuilder builder) {
		if (!requested)
			return;
		if ("true".equalsIgnoreCase(index.getSpecifics().get("oracle.index.join")))
			throw new IllegalArgumentException("Online rebuild is not supported for join indexes");
		if (subpartition && !(dialect instanceof Oracle11g))
			throw new IllegalArgumentException("Online subpartition rebuild requires Oracle 11g or later");
		if (localHash)
			throw new IllegalArgumentException("Local hash segment rebuild supports only TABLESPACE options");
		if (index.getIndexType() != null && index.getIndexType().isBitMap()
				|| "true".equalsIgnoreCase(index.getSpecifics().get("oracle.index.bitmap")))
			throw new IllegalArgumentException("Online rebuild of bitmap indexes is not supported by this generator");
		if (index.getTable() != null) {
			for (var constraint : index.getTable().getConstraints()) {
				if (constraint instanceof UniqueConstraint unique && unique.getDeferrability() != null
						&& unique.getDeferrability() != Deferrability.NotDeferrable
						&& (Objects.equals(unique.getIndexName(), index.getName())
								|| unique.getColumns().equals(index.getColumns())))
					throw new IllegalArgumentException(
							"Online rebuild cannot enforce a deferrable unique constraint: " + unique.getName());
			}
		}
		builder.space()._add("ONLINE");
	}
}
