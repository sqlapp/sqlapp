/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Severity;
import dev.sqlapp.data.schemas.NamedTypeReferenceIdentity;
import dev.sqlapp.data.schemas.NamedTypeReferenceResolution;
import dev.sqlapp.data.schemas.NamedTypeReferenceStatus;
import dev.sqlapp.data.schemas.SchemaUtils;

/**
 * Shared DDL preflight validation and trailing warning emission for named Type
 * and Domain references.
 */
public final class NamedTypeDdlValidator {

	private NamedTypeDdlValidator() {
	}

	public static boolean isDdlType(final SqlType sqlType) {
		return sqlType == SqlType.CREATE || sqlType == SqlType.ALTER || sqlType == SqlType.DROP;
	}

	/**
	 * Validates all named-type references under {@code root} and returns deduplicated
	 * trailing {@link SqlType#COMMENT} warning operations. Throws
	 * {@link IllegalArgumentException} on invalid, ambiguous, missing-schema, or
	 * strict-unresolved references.
	 */
	public static List<SqlOperation> validateAndCollectWarnings(final DbCommonObject<?> root, final Options options) {
		if (root == null) {
			return List.of();
		}
		return validateResolutions(SchemaUtils.inspectNamedTypeReferences(root), options, null);
	}

	public static List<SqlOperation> validateAndCollectWarnings(final DbCommonObject<?> root,
			final DdlGenerationScope scope) {
		if (root == null) {
			return List.of();
		}
		final Options options = scope == null ? null : scope.getOptions();
		return validateResolutions(SchemaUtils.inspectNamedTypeReferences(root), options, scope);
	}

	public static List<SqlOperation> validateAndCollectWarnings(final Collection<? extends DbCommonObject<?>> roots,
			final Options options) {
		if (roots == null || roots.isEmpty()) {
			return List.of();
		}
		final List<NamedTypeReferenceResolution> all = new ArrayList<>();
		for (final DbCommonObject<?> root : roots) {
			all.addAll(SchemaUtils.inspectNamedTypeReferences(root));
		}
		return validateResolutions(all, options, null);
	}

	public static List<SqlOperation> validateAndCollectWarnings(final Collection<? extends DbCommonObject<?>> roots,
			final DdlGenerationScope scope) {
		if (roots == null || roots.isEmpty()) {
			return List.of();
		}
		final List<NamedTypeReferenceResolution> all = new ArrayList<>();
		for (final DbCommonObject<?> root : roots) {
			all.addAll(SchemaUtils.inspectNamedTypeReferences(root));
		}
		final Options options = scope == null ? null : scope.getOptions();
		return validateResolutions(all, options, scope);
	}

	private static List<SqlOperation> validateResolutions(final List<NamedTypeReferenceResolution> resolutions,
			final Options options, final DdlGenerationScope scope) {
		if (resolutions.isEmpty()) {
			return List.of();
		}
		final boolean strict = options != null && options.isRequireResolvedNamedTypeReferences();
		final Set<NamedTypeReferenceIdentity> declared = options == null
				|| options.getExternalNamedTypePrerequisites() == null ? Set.of()
						: options.getExternalNamedTypePrerequisites();
		final Set<String> warningTexts = new LinkedHashSet<>();

		for (final NamedTypeReferenceResolution res : resolutions) {
			if (res.status() == NamedTypeReferenceStatus.NOT_APPLICABLE) {
				continue;
			}
			if (res.status() == NamedTypeReferenceStatus.INVALID || res.status() == NamedTypeReferenceStatus.AMBIGUOUS
					|| res.hasErrors()) {
				final String msg = res.diagnostics().stream()
						.filter(d -> d.severity() == Severity.ERROR)
						.map(d -> d.ownerPath() + ": " + d.message())
						.findFirst()
						.orElse("Invalid or ambiguous named-type reference: " + res.identity());
				throw new IllegalArgumentException(msg);
			}
			if (res.status() == NamedTypeReferenceStatus.UNRESOLVED) {
				final boolean isTypeName = res.effectiveSemantics() == dev.sqlapp.data.schemas.DomainReferenceSemantics.TYPE_NAME;
				final boolean missingSchema = res.diagnostics().stream()
						.anyMatch(d -> d.code() == Code.MISSING_EFFECTIVE_SCHEMA);
				if (missingSchema && isTypeName) {
					final String msg = res.diagnostics().stream()
							.filter(d -> d.code() == Code.MISSING_EFFECTIVE_SCHEMA)
							.map(d -> d.ownerPath() + ": " + d.message())
							.findFirst()
							.orElse("Missing effective schema for named-type reference: " + res.identity());
					throw new IllegalArgumentException(msg);
				}
				final NamedTypeReferenceIdentity id = res.identity();
				final boolean inScope = scope != null && scope.containsTarget(id);
				final boolean isDeclared = inScope || isDeclaredPrerequisite(id, declared);
				if (strict && !isDeclared) {
					throw new IllegalArgumentException("Unresolved named-type reference " + id.kind() + " "
							+ id.qualifiedName() + " (strict mode requires resolution or explicit prerequisite)");
				}
				if (!isDeclared && isTypeName) {
					final String ownerPath = res.diagnostics().stream()
							.map(NamedTypeReferenceDiagnostic::ownerPath)
							.filter(Objects::nonNull)
							.findFirst()
							.orElse("");
					warningTexts.add("-- WARNING: Unresolved named-type prerequisite " + id.kind() + " "
							+ id.qualifiedName() + (ownerPath.isEmpty() ? "" : " (referenced by " + ownerPath + ")"));
				}
				for (final NamedTypeReferenceDiagnostic d : res.diagnostics()) {
					if (d.code() == Code.NATIVE_NAME_MISMATCH) {
						warningTexts.add("-- WARNING: " + d.ownerPath() + ": " + d.message());
					}
				}
			} else if (res.status() == NamedTypeReferenceStatus.RESOLVED) {
				// Resolved targets (including out-of-scope) emit no prerequisite warning;
				// surface definition-authority and stale native-name advisories when present.
				for (final NamedTypeReferenceDiagnostic d : res.diagnostics()) {
					if (d.code() == Code.DEFINITION_AUTHORITY || d.code() == Code.NATIVE_NAME_MISMATCH) {
						warningTexts.add("-- WARNING: " + d.ownerPath() + ": " + d.message());
					}
				}
			}
		}

		final List<SqlOperation> warnings = new ArrayList<>(warningTexts.size());
		for (final String text : warningTexts) {
			if (scope == null || scope.recordWarning(text)) {
				warnings.add(new SqlOperation(text, SqlType.COMMENT));
			}
		}
		return warnings;
	}

	private static boolean isDeclaredPrerequisite(final NamedTypeReferenceIdentity id,
			final Set<NamedTypeReferenceIdentity> declared) {
		if (id == null || declared.isEmpty()) {
			return false;
		}
		for (final NamedTypeReferenceIdentity pre : declared) {
			if (pre.kind() == id.kind()
					&& Objects.equals(pre.effectiveSchemaName() != null ? pre.effectiveSchemaName()
							: pre.writtenSchemaName(), id.effectiveSchemaName())
					&& Objects.equals(pre.name(), id.name())) {
				return true;
			}
		}
		return false;
	}

	/** Appends trailing warning comments without disturbing the first executable SQL. */
	public static List<SqlOperation> appendTrailingWarnings(final List<SqlOperation> operations,
			final List<SqlOperation> warnings) {
		if (warnings == null || warnings.isEmpty()) {
			return operations;
		}
		final List<SqlOperation> result = new ArrayList<>(operations.size() + warnings.size());
		result.addAll(operations);
		final Set<String> existing = new LinkedHashSet<>();
		for (final SqlOperation op : operations) {
			if (op.getSqlType() == SqlType.COMMENT && op.getSqlText() != null) {
				existing.add(op.getSqlText());
			}
		}
		for (final SqlOperation w : warnings) {
			if (existing.add(w.getSqlText())) {
				result.add(w);
			}
		}
		return result;
	}
}
