/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.sql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.phoenix.util.PhoenixSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Guidepost statistics of a table and its indexes through UPDATE STATISTICS. */
public class PhoenixAnalyzeTableFactory extends AbstractAnalyzeTableFactory<PhoenixSqlBuilder> {
	/** The physical tables that are scanned. */
	public enum Scope {
		/** The table and its index tables; the server default. */
		ALL(""),
		/** The table without its index tables. */
		COLUMNS(" COLUMNS"),
		/** The index tables only. */
		INDEX(" INDEX");

		private final String option;

		Scope(String option) {
			this.option = option;
		}
	}

	private Scope scope = Scope.ALL;

	public Scope getScope() {
		return scope;
	}

	public void setScope(Scope value) {
		scope = Objects.requireNonNull(value, "scope");
	}

	@Override
	protected void addAnalyzeTable(Table table, PhoenixSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("UPDATE STATISTICS requires a table name.");
		}
		builder._add("UPDATE STATISTICS ");
		builder.name(table, getOptions().isDecorateSchemaName());
		builder._add(scope.option);
	}
}
