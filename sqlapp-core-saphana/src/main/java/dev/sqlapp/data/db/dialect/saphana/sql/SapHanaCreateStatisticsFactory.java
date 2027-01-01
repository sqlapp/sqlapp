/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Creates the data statistics objects that {@link SapHanaAnalyzeTableFactory}
 * refreshes. By default SAP HANA builds a histogram for every column whose type
 * supports it. HANA has no IF NOT EXISTS here: an existing object of the same
 * type on the same column is rejected (error 1093).
 */
public class SapHanaCreateStatisticsFactory extends AbstractTableFactory<SapHanaSqlBuilder> {
	/** Type of the data statistics objects. */
	public enum StatisticsType {
		/** One histogram for each column. */
		HISTOGRAM,
		/** Basic values, such as the row count, for each column. */
		SIMPLE,
		/** The most frequent values of each column. */
		TOPK,
		/** One object for all given columns together. */
		SKETCH,
		/** One object for all given columns together. */
		SAMPLE
	}

	/** How the data statistics objects are refreshed after their creation. */
	public enum RefreshType {
		AUTO, MANUAL
	}

	private List<String> columnNames = List.of();
	private StatisticsType statisticsType;
	private RefreshType refreshType;

	public List<String> getColumnNames() {
		return columnNames;
	}

	/** Empty lets the server choose every supported column. */
	public void setColumnNames(List<String> value) {
		for (var name : value) {
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("columnNames must not contain a blank name.");
			}
		}
		columnNames = List.copyOf(value);
	}

	public StatisticsType getStatisticsType() {
		return statisticsType;
	}

	/** Null retains the server default, a histogram. */
	public void setStatisticsType(StatisticsType value) {
		statisticsType = value;
	}

	public RefreshType getRefreshType() {
		return refreshType;
	}

	/** Null retains the server default. */
	public void setRefreshType(RefreshType value) {
		refreshType = value;
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("CREATE STATISTICS requires a table name.");
		}
		var builder = createSqlBuilder();
		builder._add("CREATE STATISTICS ON ");
		builder.name(table, getOptions().isDecorateSchemaName());
		if (!columnNames.isEmpty()) {
			builder.space().brackets(() -> {
				for (int i = 0; i < columnNames.size(); i++) {
					builder.comma(i > 0).name(columnNames.get(i));
				}
			});
		}
		if (statisticsType != null) {
			builder._add(" TYPE ")._add(statisticsType.name());
		}
		if (refreshType != null) {
			builder._add(" REFRESH TYPE ")._add(refreshType.name());
		}
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.CREATE_STATISTICS, table);
		return result;
	}
}
