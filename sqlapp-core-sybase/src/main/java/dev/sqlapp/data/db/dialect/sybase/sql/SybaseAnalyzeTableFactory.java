/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import dev.sqlapp.data.db.dialect.sybase.util.SybaseSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Table statistics of SAP ASE through UPDATE STATISTICS, retaining server defaults unless configured. */
public class SybaseAnalyzeTableFactory extends AbstractAnalyzeTableFactory<SybaseSqlBuilder> {
	/** The columns that get column statistics. */
	public enum Scope {
		/** UPDATE STATISTICS: the leading column of each index. */
		LEADING_INDEX_COLUMNS("UPDATE STATISTICS "),
		/** UPDATE INDEX STATISTICS: every column of each index. */
		INDEX_COLUMNS("UPDATE INDEX STATISTICS "),
		/** UPDATE ALL STATISTICS: every column of the table. */
		ALL_COLUMNS("UPDATE ALL STATISTICS ");

		private final String command;

		Scope(String command) {
			this.command = command;
		}
	}

	private Scope scope = Scope.LEADING_INDEX_COLUMNS;
	private Integer samplePercent;

	public Scope getScope() {
		return scope;
	}

	public void setScope(Scope value) {
		scope = java.util.Objects.requireNonNull(value, "scope");
	}

	/** Null retains the server default; otherwise 1 to 100. */
	public Integer getSamplePercent() {
		return samplePercent;
	}

	public void setSamplePercent(Integer value) {
		if (value != null && (value < 1 || value > 100)) {
			throw new IllegalArgumentException("samplePercent must be between 1 and 100.");
		}
		samplePercent = value;
	}

	@Override
	protected void addAnalyzeTable(Table table, SybaseSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("UPDATE STATISTICS requires a table name.");
		}
		builder._add(scope.command);
		builder.name(table, getOptions().isDecorateSchemaName());
		if (samplePercent != null) {
			builder._add(" WITH SAMPLING = ")._add(samplePercent.toString())._add(" PERCENT");
		}
	}
}
