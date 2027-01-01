/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import dev.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Table statistics through UPDATE STATISTICS, retaining server defaults unless configured. */
public class InformixAnalyzeTableFactory extends AbstractAnalyzeTableFactory<InformixSqlBuilder> {
	/** LOW updates counts and index statistics; MEDIUM and HIGH also build data distributions. */
	public enum Mode {
		LOW, MEDIUM, HIGH
	}

	private Mode mode;
	private boolean force;

	/** Null retains the server default, which is LOW. */
	public Mode getMode() {
		return mode;
	}

	public void setMode(Mode value) {
		mode = value;
	}

	/**
	 * Updates statistics that the server regards as current too. Requires Informix
	 * 11.70; otherwise AUTO_STAT_MODE may skip a table with few changes.
	 */
	public boolean isForce() {
		return force;
	}

	public void setForce(boolean value) {
		force = value;
	}

	@Override
	protected void addAnalyzeTable(Table table, InformixSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("UPDATE STATISTICS requires a table name.");
		}
		builder._add("UPDATE STATISTICS ");
		if (mode != null) {
			builder._add(mode.name())._add(" ");
		}
		builder._add("FOR TABLE ");
		builder.name(table, getOptions().isDecorateSchemaName());
		if (force) {
			builder._add(" FORCE");
		}
	}
}
