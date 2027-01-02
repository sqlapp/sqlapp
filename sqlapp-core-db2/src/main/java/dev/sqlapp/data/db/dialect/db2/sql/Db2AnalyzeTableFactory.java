/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * Table and index statistics of Db2 LUW through RUNSTATS. By default it gathers
 * what automatic statistics collection gathers, because a RUNSTATS without
 * distribution statistics drops the existing ones.
 */
public class Db2AnalyzeTableFactory extends AbstractAnalyzeTableFactory<Db2SqlBuilder> {
	private Double samplePercent;
	private boolean distribution = true;
	private boolean indexes = true;

	/** Null reads the whole table; otherwise a row sample (BERNOULLI), above 0 up to 100. */
	public Double getSamplePercent() {
		return samplePercent;
	}

	public void setSamplePercent(Double value) {
		if (value != null && !(value > 0 && value <= 100)) {
			throw new IllegalArgumentException("samplePercent must be above 0 and at most 100.");
		}
		samplePercent = value;
	}

	/** Column distribution statistics; true by default. */
	public boolean isDistribution() {
		return distribution;
	}

	public void setDistribution(boolean value) {
		distribution = value;
	}

	/** Statistics of all indexes; true by default. */
	public boolean isIndexes() {
		return indexes;
	}

	public void setIndexes(boolean value) {
		indexes = value;
	}

	@Override
	protected void addAnalyzeTable(Table table, Db2SqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("RUNSTATS requires a table name.");
		}
		builder._add("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE ");
		if (getOptions().isDecorateSchemaName() && table.getSchemaName() != null) {
			if (table.getSchemaName().isBlank()) {
				throw new IllegalArgumentException("RUNSTATS schema must not be blank.");
			}
			builder._add(identifier(table.getSchemaName()));
		} else {
			// RUNSTATS needs a qualified name, and the command text knows no special registers.
			builder._add("\"' || REPLACE(CURRENT SCHEMA, '\"', '\"\"') || '\"");
		}
		builder._add(".")._add(identifier(table.getName()));
		if (distribution) {
			builder._add(" WITH DISTRIBUTION");
		}
		if (indexes) {
			builder._add(" AND SAMPLED DETAILED INDEXES ALL");
		}
		if (samplePercent != null) {
			builder._add(" TABLESAMPLE BERNOULLI(")
					._add(java.math.BigDecimal.valueOf(samplePercent).toPlainString())._add(")");
		}
		builder._add("')");
	}

	/** A delimited identifier inside the string literal of the command. */
	private static String identifier(String name) {
		return "\"" + name.replace("\"", "\"\"").replace("'", "''") + "\"";
	}
}
