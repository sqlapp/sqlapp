/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.sql;

import java.util.List;
import java.util.stream.Collectors;
import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateTableFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

/**
 * Catalog definitions include Cockroach storage/index syntax not representable
 * by PostgreSQL factories.
 */
public class CockroachCreateTableFactory extends PostgresCreateTableFactory {
	@Override
	protected void addCreateIndexDefinition(Table table, dev.sqlapp.data.schemas.Index index,
			List<SqlOperation> result) {
		if (table.getConstraints().getUniqueConstraints().stream()
				.anyMatch(c -> c.getIndex() != null && (java.util.Objects.equals(c.getName(), index.getName())
						|| java.util.Objects.equals(c.getIndex().getName(), index.getName()))))
			return;
		super.addCreateIndexDefinition(table, index, result);
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getDefinition() == null || table.getDefinition().isEmpty())
			return super.createSql(table);
		var result = new java.util.ArrayList<SqlOperation>();
		var builder = createSqlBuilder();
		builder._add(dev.sqlapp.data.db.dialect.cockroach.util.CockroachPlacement.definition(table));
		addSql(result, builder, SqlType.CREATE, table);
		return result;
	}

	@Override
	protected void addOption(Table table, PostgresSqlBuilder builder) {
		super.addOption(table, builder);
		addPartitioning(table.getPartitioning(), builder);
		String locality = table.getSpecifics().get("COCKROACH_LOCALITY");
		if (locality != null)
			builder._add(" LOCALITY ")
					._add(dev.sqlapp.data.db.dialect.cockroach.util.CockroachPlacement.locality(locality));
	}

	private void addPartitioning(Partitioning partitioning, PostgresSqlBuilder builder) {
		if (partitioning == null || partitioning.getPartitions().isEmpty()) {
			return;
		}
		PartitioningType type = partitioning.getPartitioningType();
		if (type != PartitioningType.List && type != PartitioningType.Range) {
			throw new IllegalArgumentException("CockroachDB table partitioning supports LIST or RANGE only: " + type);
		}
		String columns = partitioning.getPartitioningColumns().stream()
				.map(c -> dev.sqlapp.data.db.dialect.cockroach.util.CockroachPlacement.quote(c.getName()))
				.collect(Collectors.joining(", "));
		if (columns.isEmpty()) {
			throw new IllegalArgumentException("CockroachDB table partitioning requires at least one column");
		}
		builder._add(" PARTITION BY ")._add(type == PartitioningType.List ? "LIST" : "RANGE")._add(" (")._add(columns)
				._add(") (");
		for (int i = 0; i < partitioning.getPartitions().size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			Partition partition = partitioning.getPartitions().get(i);
			builder._add("PARTITION ")
					._add(dev.sqlapp.data.db.dialect.cockroach.util.CockroachPlacement.quote(partition.getName()));
			if (type == PartitioningType.List) {
				String value = partition.getHighValue();
				if (value == null || value.isBlank()) {
					throw new IllegalArgumentException(
							"CockroachDB LIST partition requires a value: " + partition.getName());
				}
				builder._add(" VALUES IN ")._add(parenthesized(value));
			} else {
				String low = partition.getLowValue();
				String high = partition.getHighValue();
				if (low == null || low.isBlank() || high == null || high.isBlank()) {
					throw new IllegalArgumentException(
							"CockroachDB RANGE partition requires both lowValue and highValue: " + partition.getName());
				}
				builder._add(" VALUES FROM ")._add(parenthesized(low))._add(" TO ")._add(parenthesized(high));
			}
		}
		builder._add(")");
	}

	private static String parenthesized(String value) {
		String trimmed = value.trim();
		return trimmed.startsWith("(") && trimmed.endsWith(")") ? trimmed : "(" + trimmed + ")";
	}
}
