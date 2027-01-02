/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.db2.Db2_1010;
import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** {@code REORG TABLE} through {@code SYSPROC.ADMIN_CMD}, which JDBC can execute. */
public class Db2OptimizeTableFactory extends AbstractOptimizeTableFactory<Db2SqlBuilder> {

	/** How Db2 reorganizes the table. */
	public enum Mode {
		/** Rebuilds the table and its indexes; others can only read the table, and not at the end. */
		CLASSIC(""),
		/**
		 * Moves the rows inside the table while others write. The call returns at once,
		 * and the reorganization goes on in the background.
		 */
		INPLACE(" INPLACE ALLOW WRITE ACCESS START"),
		/**
		 * Only returns empty extents of a multidimensional clustering, insert time
		 * clustering or column-organized table to the table space, from Db2 10.1.
		 */
		RECLAIM_EXTENTS(" RECLAIM EXTENTS ALLOW WRITE ACCESS");

		private final String clause;

		Mode(String clause) {
			this.clause = clause;
		}
	}

	private Mode mode = Mode.CLASSIC;

	/** {@link Mode#CLASSIC} by default. */
	public Mode getMode() {
		return mode;
	}

	public void setMode(Mode value) {
		mode = Objects.requireNonNull(value, "mode");
	}

	@Override
	protected void addTableCommand(Table table, Db2SqlBuilder builder) {
		if (mode == Mode.RECLAIM_EXTENTS && !(getDialect() instanceof Db2_1010)) {
			throw new IllegalArgumentException("REORG TABLE ... RECLAIM EXTENTS requires Db2 LUW 10.1 or later.");
		}
		Db2AnalyzeTableFactory.addCommand("REORG", table, getOptions().isDecorateSchemaName(), builder);
		builder._add(mode.clause)._add("')");
	}
}
