/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.bulk;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationMode;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;

/**
 * Selects the columns actually written by a migration for default verification.
 */
public final class BulkMigrationVerificationColumns {
	private BulkMigrationVerificationColumns() {
	}

	public static List<String> resolve(final Table table, final BulkMigrationMode mode, final BulkOption bulkOption,
			final BulkUpsertOption upsertOption) {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(mode, "mode");
		if (mode == BulkMigrationMode.UPSERT) {
			return BulkUpsertPlan.resolve(table, upsertOption).getStagingColumns().stream()
					.map(column -> column.getName()).toList();
		}
		final BulkOption option = bulkOption == null ? BulkOption.defaults() : bulkOption;
		return table.getColumns().stream().filter(column -> !column.isHidden())
				.filter(column -> column.getFormula() == null || column.getFormula().isEmpty())
				.filter(column -> !column.isIdentity() || option.isKeepIdentity()).map(column -> column.getName())
				.toList();
	}
}
