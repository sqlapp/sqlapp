/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;

final class EntityPartitionPolicies {
	private EntityPartitionPolicies() {}

	static List<PartitionPolicy> resolve(List<SchemaDeclarationResult.DeclaredTable> tables) {
		var policies = new ArrayList<PartitionPolicy>();
		var ids = new HashSet<String>();
		var catalogs = tables.stream().filter(t -> t.type().isAnnotationPresent(DbPartitioning.class))
				.map(SchemaDeclarationResult.DeclaredTable::catalog).distinct().toList();
		if (catalogs.size() > 1) {
			throw new MappingException("@DbPartitioning maintenance policies must target one catalog; generate each catalog separately");
		}
		for (var table : tables) {
			var annotation = table.type().getAnnotation(DbPartitioning.class);
			if (annotation == null) continue;
			try {
				String column = table.columns().get(annotation.property());
				if (column == null) throw new IllegalArgumentException("Unknown or unmapped property " + annotation.property());
				String target = table.schema() == null ? table.name() : table.schema() + "." + table.name();
				if (table.name().contains(".") || (table.schema() != null && table.schema().contains(".")))
					throw new IllegalArgumentException("Maintenance table names cannot contain dots: " + target);
				if (tables.stream().filter(other -> java.util.Objects.equals(table.schema(), other.schema())
						&& table.name().equals(other.name())).count() != 1) {
					throw new IllegalArgumentException("Ambiguous maintenance table " + target);
				}
				String id = annotation.id().isEmpty() ? target : annotation.id();
				if (!ids.add(id)) throw new IllegalArgumentException("Duplicate partition policy id " + id);
				if (annotation.retention() < 0) throw new IllegalArgumentException("retention must be zero or positive");
				var start = annotation.start().isEmpty() ? null : annotation.start().contains("T")
					? LocalDateTime.parse(annotation.start()) : LocalDate.parse(annotation.start()).atStartOfDay();
				policies.add(new PartitionPolicy(id, table.schema(), table.name(),
					new PartitionInterval(annotation.interval(), annotation.yearStartMonth()),
					ZoneId.of(annotation.timeZone()), annotation.ahead(),
					annotation.retention() == 0 ? null : annotation.retention(),
					annotation.nameTemplate().isEmpty() ? null : annotation.nameTemplate(),
					null, null, null, null, true, !annotation.nameTemplate().isEmpty(), column, start,
					subpartition(table, annotation.subpartitionBy())));
			} catch (IllegalArgumentException | DateTimeException e) {
				throw new MappingException("@DbPartitioning of " + table.type().getName() + ": " + e.getMessage(), e);
			}
		}
		return List.copyOf(policies);
	}

	private static SubpartitionPolicy subpartition(SchemaDeclarationResult.DeclaredTable table,
			DbSubpartitioning annotation) {
		if (annotation.property().isEmpty() && annotation.count() == 0) {
			return null;
		}
		String column = table.columns().get(annotation.property());
		if (column == null) {
			throw new IllegalArgumentException("subpartitionBy.property names an unknown or unmapped property: "
					+ annotation.property());
		}
		return new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, column, annotation.count());
	}
}
