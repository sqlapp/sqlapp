/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.partition;

import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Partition maintenance DDL factory for Google BigQuery.
 * <p>
 * BigQuery creates date/time partitions automatically on write. Dropping an
 * expired date partition emits a partition-pruned {@code DELETE} over the
 * half-open range {@code [start, end)}, which BigQuery executes as a zero-byte
 * metadata drop when the filter matches whole partitions.
 * </p>
 */
public class BigQueryPartitionDdlFactory implements PartitionDdlFactory {

	private static final DateTimeFormatter DAILY_ID = DateTimeFormatter.BASIC_ISO_DATE;
	private static final DateTimeFormatter MONTHLY_ID = DateTimeFormatter.ofPattern("yyyyMM");

	private static final Pattern TRUNC = Pattern.compile("(?is)(?:TIMESTAMP|DATETIME|DATE)_TRUNC\\(\\s*([^,()]+?)\\s*,.*\\)");

	private final Dialect dialect;

	public BigQueryPartitionDdlFactory(final Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.DROP_PARTITION);
	}

	@Override
	public boolean usesInJvmRunLock() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	@Override
	public boolean requiresNoTransaction(final DetachMode mode) {
		return true;
	}

	@Override
	public List<SqlOperation> createPartition(final Table parent, final Table partition, final PartitionBound bound) {
		throw new IllegalArgumentException("BigQuery creates partitions automatically on write");
	}

	@Override
	public List<SqlOperation> detachPartition(final Table parent, final Table partition, final DetachMode mode) {
		throw new IllegalArgumentException("BigQuery does not support DETACH PARTITION");
	}

	@Override
	public List<SqlOperation> dropPartition(final Table parent, final Table partition) {
		if (partition == null || CommonUtils.isEmpty(partition.getName())) {
			throw new IllegalArgumentException("BigQuery partition_id is required");
		}
		final String expr = parent.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY);
		if (CommonUtils.isEmpty(expr)) {
			throw new IllegalArgumentException("BigQuery table has no PARTITION BY expression: " + parent.getName());
		}
		final String partitionId = partition.getName().trim();
		final LocalDate start;
		final LocalDate end;
		if (partitionId.matches("\\d{8}")) {
			start = LocalDate.parse(partitionId, DAILY_ID);
			end = start.plusDays(1);
		} else if (partitionId.matches("\\d{6}")) {
			final YearMonth ym = YearMonth.parse(partitionId, MONTHLY_ID);
			start = ym.atDay(1);
			end = ym.plusMonths(1).atDay(1);
		} else if (partitionId.matches("\\d{4}")) {
			final Year y = Year.of(Integer.parseInt(partitionId));
			start = y.atDay(1);
			end = y.plusYears(1).atDay(1);
		} else {
			throw new IllegalArgumentException("Unsupported BigQuery partition_id format for drop: " + partitionId);
		}
		final String upperExpr = expr.trim().toUpperCase(java.util.Locale.ROOT);
		if (upperExpr.startsWith("RANGE_BUCKET(")) {
			throw new IllegalArgumentException(
					"BigQuery range-bucket partitions are not supported by date partition drop: " + expr);
		}
		final String literalKind = resolveTemporalKind(parent, expr, upperExpr);
		// A condition on the column itself, not on TRUNC(column), is what BigQuery accepts for
		// every granularity of a table with require_partition_filter.
		final Matcher truncated = TRUNC.matcher(expr.trim());
		final String operand = truncated.matches() ? truncated.group(1) : expr;
		final String lowerLiteral = formatTemporalLiteral(literalKind, start);
		final String upperLiteral = formatTemporalLiteral(literalKind, end);
		final BigQuerySqlBuilder builder = (BigQuerySqlBuilder) dialect.createSqlBuilder();
		builder.delete().from().name(parent, true)
				.space().where().space()._add(operand)._add(" >= ")._add(lowerLiteral)
				._add(" AND ")._add(operand)._add(" < ")._add(upperLiteral);
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP_PARTITION, partition));
	}

	private String resolveTemporalKind(final Table parent, final String expr, final String upperExpr) {
		if (upperExpr.startsWith("TIMESTAMP_TRUNC(")) {
			return "TIMESTAMP";
		}
		if (upperExpr.startsWith("DATETIME_TRUNC(")) {
			return "DATETIME";
		}
		if (upperExpr.startsWith("DATE(") || upperExpr.startsWith("DATE_TRUNC(")) {
			return "DATE";
		}
		final String unquoted = dialect.unquote(expr.trim());
		final var col = parent.getColumns().get(unquoted);
		if (col != null && col.getDataType() != null) {
			return switch (col.getDataType()) {
			case TIMESTAMP, TIMESTAMP_WITH_TIMEZONE -> "TIMESTAMP";
			case DATETIME -> "DATETIME";
			default -> "DATE";
			};
		}
		return "DATE";
	}

	private static String formatTemporalLiteral(final String kind, final LocalDate date) {
		return switch (kind) {
		case "TIMESTAMP" -> "TIMESTAMP '" + date + " 00:00:00+00'";
		case "DATETIME" -> "DATETIME '" + date + " 00:00:00'";
		default -> "DATE '" + date + "'";
		};
	}
}
