/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.schemas.Table;

/** MySQL CREATE TABLE with the TiDB {@code SHARD_ROW_ID_BITS} table option. */
public class TiDbCreateTableFactory extends MySqlCreateTableFactory {
	@Override
	public java.util.List<dev.sqlapp.data.db.sql.SqlOperation> createSql(Table table) {
		var result = new java.util.ArrayList<>(super.createSql(table));
		String replicas = table.getSpecifics().get(TiDB.TIFLASH_REPLICAS);
		String labels = table.getSpecifics().get(TiDB.TIFLASH_LABELS);
		if (labels != null && replicas == null) throw new IllegalArgumentException("TiFlash labels require tidb_tiflash_replicas");
		if (replicas != null) {
			String schema = table.getSchemaName();
			if (schema == null) schema = table.getCatalogName();
			String name = (schema == null || "def".equals(schema) ? "" : getDialect().quoteIdentifier(schema) + ".")
					+ getDialect().quoteIdentifier(table.getName());
			String sql = "ALTER TABLE " + name + " SET TIFLASH REPLICA "
					+ integer(TiDB.TIFLASH_REPLICAS, replicas, java.math.BigInteger.valueOf(Integer.MAX_VALUE));
			if (labels != null && !labels.isEmpty()) {
				if (!labels.matches("[A-Za-z0-9_.-]+(?:,[A-Za-z0-9_.-]+)*"))
					throw new IllegalArgumentException("Invalid TiFlash location labels: " + labels);
				sql += " LOCATION LABELS " + java.util.Arrays.stream(labels.split(","))
						.map(label -> "'" + label + "'").collect(java.util.stream.Collectors.joining(","));
			}
			result.add(new dev.sqlapp.data.db.sql.SqlOperation(sql, dev.sqlapp.data.db.sql.SqlType.ALTER, table));
		}
		return result;
	}

	@Override
	protected void addTableOption(final Table table, final MySqlSqlBuilder builder) {
		super.addTableOption(table, builder);
		final String bits = table.getSpecifics().get(TiDB.SHARD_ROW_ID_BITS);
		if (bits != null) {
			if (!bits.trim().matches("\\d{1,2}")) {
				throw new IllegalArgumentException(
						"Invalid TiDB " + TiDB.SHARD_ROW_ID_BITS + " '" + bits + "' of table " + table.getName());
			}
			builder.space().property(TiDB.SHARD_ROW_ID_BITS, Integer.valueOf(bits.trim()));
		}
		for (String option : java.util.List.of(TiDB.AUTO_ID_CACHE, TiDB.PRE_SPLIT_REGIONS)) {
			String value = table.getSpecifics().get(option);
			if (value != null) builder.space()._add(option + "=" + integer(option, value,
					option.equals(TiDB.PRE_SPLIT_REGIONS) ? java.math.BigInteger.valueOf(15)
							: java.math.BigInteger.valueOf(Long.MAX_VALUE)));
		}
		String policy = table.getSpecifics().get(TiDB.PLACEMENT_POLICY);
		if (policy != null) {
			if (policy.isBlank()) throw new IllegalArgumentException("PLACEMENT_POLICY must not be blank");
			builder.space()._add("PLACEMENT POLICY=" + getDialect().quoteIdentifier(policy));
		}
		String column = table.getSpecifics().get(TiDB.TTL_COLUMN);
		boolean hasTtl = column != null;
		for (String option : java.util.List.of(TiDB.TTL_INTERVAL, TiDB.TTL_UNIT, TiDB.TTL_ENABLE, TiDB.TTL_JOB_INTERVAL)) {
			if (table.getSpecifics().get(option) != null && !hasTtl)
				throw new IllegalArgumentException(option + " requires tidb_ttl_column");
		}
		if (hasTtl) {
			if (table.getColumns().get(column) == null) throw new IllegalArgumentException("Unknown TTL column: " + column);
			String interval = integer(TiDB.TTL_INTERVAL, table.getSpecifics().get(TiDB.TTL_INTERVAL),
					java.math.BigInteger.valueOf(Long.MAX_VALUE));
			if ("0".equals(interval)) throw new IllegalArgumentException("TTL interval must be positive");
			String unit = table.getSpecifics().get(TiDB.TTL_UNIT);
			if (unit == null || !unit.toUpperCase(java.util.Locale.ROOT).matches("YEAR|MONTH|WEEK|DAY|HOUR|MINUTE|SECOND"))
				throw new IllegalArgumentException("Invalid or missing TiDB TTL unit: " + unit);
			builder.space()._add("TTL=" + getDialect().quoteIdentifier(column) + " + INTERVAL " + interval + " "
					+ unit.toUpperCase(java.util.Locale.ROOT));
			String enabled = table.getSpecifics().get(TiDB.TTL_ENABLE);
			if (enabled != null) {
				if (!enabled.equalsIgnoreCase("ON") && !enabled.equalsIgnoreCase("OFF"))
					throw new IllegalArgumentException("TTL_ENABLE must be ON or OFF");
				builder.space()._add("TTL_ENABLE='" + enabled.toUpperCase(java.util.Locale.ROOT) + "'");
			}
			String job = table.getSpecifics().get(TiDB.TTL_JOB_INTERVAL);
			if (job != null) {
				if (!job.matches("(?:[0-9]+(?:\\.[0-9]+)?(?:ns|us|ms|s|m|h))+"))
					throw new IllegalArgumentException("Invalid TTL_JOB_INTERVAL: " + job);
				builder.space()._add("TTL_JOB_INTERVAL='" + job + "'");
			}
		}
	}

	private static String integer(String option, String value, java.math.BigInteger max) {
		if (value == null || !value.matches("[0-9]+")) throw new IllegalArgumentException(option + " requires a nonnegative integer");
		java.math.BigInteger number = new java.math.BigInteger(value);
		if (number.compareTo(max) > 0) throw new IllegalArgumentException(option + " exceeds " + max);
		return number.toString();
	}
}
