/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Severity;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Inspects BigQuery partitioned tables and parses active partition IDs
 * ({@code YYYYMMDD}, {@code YYYYMM}, {@code YYYY}) into half-open
 * {@link PartitionBound} ranges.
 */
public class BigQueryPartitionInspector implements PartitionInspector {

	/** Specifics key carrying newline-separated active partition IDs. */
	public static final String ACTIVE_PARTITIONS_KEY = "bigquery.active_partitions";

	private static final DateTimeFormatter DAILY_ID = DateTimeFormatter.BASIC_ISO_DATE;
	private static final DateTimeFormatter MONTHLY_ID = DateTimeFormatter.ofPattern("yyyyMM");

	@Override
	public boolean isAutoPartitioned(final Table parent) {
		return true;
	}

	@Override
	public String partitionExpression(final Table parent) {
		return parent.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY);
	}

	@Override
	public List<PartitionPlanIssue> validateTable(final Table parent, final Collection<Table> tables) {
		final List<PartitionPlanIssue> issues = new ArrayList<>();
		final String expr = partitionExpression(parent);
		if (CommonUtils.isEmpty(expr)) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.NOT_RANGE_PARTITIONED, null, null,
					"BigQuery table has no PARTITION BY expression: " + parent.getName()));
		}
		return issues;
	}

	@Override
	public List<ExistingPartition> partitionsOf(final Table parent, final Collection<Table> tables) {
		final String raw = parent.getSpecifics().get(ACTIVE_PARTITIONS_KEY);
		if (CommonUtils.isEmpty(raw)) {
			return List.of();
		}
		final List<ExistingPartition> result = new ArrayList<>();
		for (String line : raw.split("\n")) {
			final String partitionId = line.trim();
			if (partitionId.isEmpty() || "__NULL__".equals(partitionId) || "__UNPARTITIONED__".equals(partitionId)) {
				continue;
			}
			final PartitionBound bound = parsePartitionId(partitionId);
			result.add(new ExistingPartition(parent.getSchemaName(), partitionId, bound, ExistingPartition.Kind.TABLE,
					false));
		}
		return result;
	}

	static PartitionBound parsePartitionId(final String partitionId) {
		if (partitionId.matches("\\d{8}")) {
			final LocalDate day = LocalDate.parse(partitionId, DAILY_ID);
			return PartitionBound.range(List.of(dateValue(day)), List.of(dateValue(day.plusDays(1))), partitionId);
		}
		if (partitionId.matches("\\d{6}")) {
			final YearMonth ym = YearMonth.parse(partitionId, MONTHLY_ID);
			return PartitionBound.range(List.of(dateValue(ym.atDay(1))),
					List.of(dateValue(ym.plusMonths(1).atDay(1))), partitionId);
		}
		if (partitionId.matches("\\d{4}")) {
			final Year year = Year.of(Integer.parseInt(partitionId));
			return PartitionBound.range(List.of(dateValue(year.atDay(1))),
					List.of(dateValue(year.plusYears(1).atDay(1))), partitionId);
		}
		return PartitionBound.unknown(partitionId);
	}

	private static PartitionBoundValue dateValue(final LocalDate date) {
		return new PartitionBoundValue(PartitionBoundValue.Kind.VALUE, date.toString(), date);
	}

	@Override
	public PartitionEnvironment observe(final Connection connection) throws SQLException {
		return new PartitionEnvironment("BigQuery", null, null, "UTC");
	}
}
