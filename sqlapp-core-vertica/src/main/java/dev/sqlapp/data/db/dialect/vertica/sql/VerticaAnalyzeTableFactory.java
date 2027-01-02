/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import java.math.BigDecimal;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Statistics of all projections of a table through ANALYZE_STATISTICS. */
public class VerticaAnalyzeTableFactory extends AbstractAnalyzeTableFactory<VerticaSqlBuilder> {
	private Double samplePercent;

	/** Null retains the server default, a fixed-size sample; otherwise above 0 up to 100. */
	public Double getSamplePercent() {
		return samplePercent;
	}

	public void setSamplePercent(Double value) {
		if (value != null && !(value > 0 && value <= 100)) {
			throw new IllegalArgumentException("samplePercent must be above 0 and at most 100.");
		}
		samplePercent = value;
	}

	@Override
	protected void addAnalyzeTable(Table table, VerticaSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("ANALYZE_STATISTICS requires a table name.");
		}
		builder._add("SELECT ANALYZE_STATISTICS(");
		builder._add(tableLiteral(table, getOptions().isDecorateSchemaName()));
		if (samplePercent != null) {
			builder._add(", ")._add(BigDecimal.valueOf(samplePercent).toPlainString());
		}
		builder._add(")");
	}

	/** The name of a table as the string argument of a Vertica function. */
	static String tableLiteral(Table table, boolean withSchema) {
		return "'" + (withSchema && table.getSchemaName() != null ? identifier(table.getSchemaName()) + "." : "")
				+ identifier(table.getName()) + "'";
	}

	/** A quoted identifier inside the string literal of the function. */
	private static String identifier(String name) {
		return "\"" + name.replace("\"", "\"\"").replace("'", "''") + "\"";
	}
}
