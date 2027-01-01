package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Table statistics through DBMS_STATS, retaining server defaults unless configured. */
public class OracleAnalyzeTableFactory extends AbstractAnalyzeTableFactory<OracleSqlBuilder> {
	private Double estimatePercent;
	private Boolean cascade;

	/** Null retains the server sampling preference; otherwise [0.000001, 100]. */
	public Double getEstimatePercent() { return estimatePercent; }

	public void setEstimatePercent(Double value) {
		if (value != null && (!Double.isFinite(value) || value < 0.000001 || value > 100)) {
			throw new IllegalArgumentException("estimatePercent must be finite and between 0.000001 and 100.");
		}
		estimatePercent = value;
	}

	/** Null retains the server preference for gathering index statistics. */
	public Boolean getCascade() { return cascade; }

	public void setCascade(Boolean value) { cascade = value; }

	@Override
	protected void addAnalyzeTable(Table table, OracleSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("DBMS_STATS.GATHER_TABLE_STATS requires a table name.");
		}
		builder._add("BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => ");
		if (getOptions().isDecorateSchemaName() && table.getSchemaName() != null) {
			if (table.getSchemaName().isBlank()) {
				throw new IllegalArgumentException("Statistics owner must not be blank.");
			}
			builder._add(identifierLiteral(table.getSchemaName()));
		} else {
			builder._add("'\"' || REPLACE(SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA'), '\"', '\"\"') || '\"'");
		}
		builder._add(", tabname => ")._add(identifierLiteral(table.getName()));
		if (estimatePercent != null) {
			builder._add(", estimate_percent => ")._add(estimatePercent.toString());
		}
		if (cascade != null) {
			builder._add(", cascade => ")._add(cascade ? "TRUE" : "FALSE");
		}
		builder._add("); END;");
	}

	private static String identifierLiteral(String name) {
		return "'\"" + name.replace("\"", "\"\"").replace("'", "''") + "\"'";
	}
}
