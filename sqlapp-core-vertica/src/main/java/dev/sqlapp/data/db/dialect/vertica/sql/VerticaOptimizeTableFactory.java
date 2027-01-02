/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Reorganizes the storage of all projections of a table. */
public class VerticaOptimizeTableFactory extends AbstractOptimizeTableFactory<VerticaSqlBuilder> {

	/** What Vertica does with the storage containers. */
	public enum Mode {
		/** Merges the storage containers, as the Tuple Mover does in the background. */
		MERGEOUT,
		/**
		 * Rewrites the containers without the rows deleted before the ancient history
		 * mark. The mark is not moved, so later deletions stay.
		 */
		PURGE
	}

	private Mode mode = Mode.MERGEOUT;

	/** {@link Mode#MERGEOUT} by default. */
	public Mode getMode() {
		return mode;
	}

	public void setMode(Mode value) {
		mode = Objects.requireNonNull(value, "mode");
	}

	@Override
	protected void addTableCommand(Table table, VerticaSqlBuilder builder) {
		builder._add(mode == Mode.PURGE ? "SELECT PURGE_TABLE(" : "SELECT DO_TM_TASK('mergeout', ");
		builder._add(VerticaAnalyzeTableFactory.tableLiteral(table, getOptions().isDecorateSchemaName()));
		builder._add(")");
	}
}
