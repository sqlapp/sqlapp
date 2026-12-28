/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.migration.assessment;

import java.util.List;
import java.util.Objects;
import dev.sqlapp.data.schemas.migration.assessment.MigrationAssessment.ObjectId;

/**
 * Validated mapping with canonical source identities retained in the report.
 */
public record ResolvedMigrationTargetMapping(String mappingFingerprint, String targetDatabase, String targetVersion,
		List<TableMapping> tables) {
	public ResolvedMigrationTargetMapping {
		Objects.requireNonNull(mappingFingerprint, "mappingFingerprint");
		tables = tables == null ? List.of() : List.copyOf(tables);
	}

	public record TableMapping(ObjectId sourceTable, String targetSchema, String targetTable,
			List<String> checkExpressions, List<ColumnMapping> columns) {
		public TableMapping(final ObjectId sourceTable, final String targetSchema, final String targetTable,
				final List<ColumnMapping> columns) {
			this(sourceTable, targetSchema, targetTable, List.of(), columns);
		}

		public TableMapping {
			Objects.requireNonNull(sourceTable, "sourceTable");
			checkExpressions = checkExpressions == null ? List.of() : List.copyOf(checkExpressions);
			columns = List.copyOf(columns);
		}
	}

	public record ColumnMapping(ObjectId sourceColumn, String targetColumn, String targetType, Boolean nullable,
			Boolean identity, String defaultExpression, String conversion,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String copyType) {
		public ColumnMapping(final ObjectId sourceColumn, final String targetColumn, final String targetType,
				final Boolean nullable, final Boolean identity, final String defaultExpression,
				final String conversion) {
			this(sourceColumn, targetColumn, targetType, nullable, identity, defaultExpression, conversion, null);
		}

		public ColumnMapping(final ObjectId sourceColumn, final String targetColumn, final String targetType,
				final Boolean nullable, final Boolean identity, final String conversion) {
			this(sourceColumn, targetColumn, targetType, nullable, identity, null, conversion, null);
		}

		public ColumnMapping(final ObjectId sourceColumn, final String targetColumn, final String targetType,
				final Boolean nullable, final String conversion) {
			this(sourceColumn, targetColumn, targetType, nullable, null, null, conversion, null);
		}

		public ColumnMapping {
			Objects.requireNonNull(sourceColumn, "sourceColumn");
		}
	}
}
