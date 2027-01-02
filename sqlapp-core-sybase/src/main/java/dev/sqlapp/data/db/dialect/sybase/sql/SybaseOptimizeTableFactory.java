/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.sybase.util.SybaseSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** {@code REORG}, which ASE refuses inside a transaction. */
public class SybaseOptimizeTableFactory extends AbstractOptimizeTableFactory<SybaseSqlBuilder> {

	/** How ASE reorganizes the table. */
	public enum Mode {
		/**
		 * Rebuilds the table and its indexes under an exclusive lock. The database needs
		 * the option {@code select into/bulkcopy/pllsort}.
		 */
		REBUILD,
		/**
		 * Reclaims space page by page in short transactions, so others can go on. Not for a
		 * table with allpages locking.
		 */
		COMPACT
	}

	private Mode mode = Mode.REBUILD;

	/** {@link Mode#REBUILD} by default. */
	public Mode getMode() {
		return mode;
	}

	public void setMode(Mode value) {
		mode = Objects.requireNonNull(value, "mode");
	}

	@Override
	protected void addTableCommand(Table table, SybaseSqlBuilder builder) {
		builder._add("REORG ")._add(mode.name())._add(" ");
		builder.name(table, getOptions().isDecorateSchemaName());
	}
}
