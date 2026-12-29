/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DbObjectCollection;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.NamedTypeReferenceIdentity;
import dev.sqlapp.data.schemas.NamedTypeReferenceKind;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Type;

/**
 * Invocation-local scope passed through DDL generation entry points so batch,
 * schema and catalog generators share the full set of in-scope targets,
 * options, and deduplicated warnings without relying on global or thread-local
 * state.
 */
public final class DdlGenerationScope {

	private final Options options;
	private final Set<NamedTypeReferenceIdentity> inScopeTargets;
	private final Set<String> recordedWarnings = new LinkedHashSet<>();
	private final boolean batchManaged;

	private DdlGenerationScope(final Options options, final Set<NamedTypeReferenceIdentity> inScopeTargets,
			final boolean batchManaged) {
		this.options = options;
		this.inScopeTargets = Collections.unmodifiableSet(inScopeTargets);
		this.batchManaged = batchManaged;
	}

	/** Creates a batch-managed scope covering all supplied root objects. */
	public static DdlGenerationScope of(final Options options, final Collection<? extends DbCommonObject<?>> roots) {
		final Set<NamedTypeReferenceIdentity> targets = new LinkedHashSet<>();
		if (roots != null) {
			for (final DbCommonObject<?> root : roots) {
				collectTargets(root, targets);
			}
		}
		return new DdlGenerationScope(options, targets, true);
	}

	/** Creates a batch-managed scope covering a single root object. */
	public static DdlGenerationScope of(final Options options, final DbCommonObject<?> root) {
		final Set<NamedTypeReferenceIdentity> targets = new LinkedHashSet<>();
		collectTargets(root, targets);
		return new DdlGenerationScope(options, targets, true);
	}

	public Options getOptions() {
		return options;
	}

	public Set<NamedTypeReferenceIdentity> getInScopeTargets() {
		return inScopeTargets;
	}

	/**
	 * Returns {@code true} when an outer batch, schema or catalog generator owns
	 * final warning emission for this scope.
	 */
	public boolean isBatchManaged() {
		return batchManaged;
	}

	/**
	 * Returns {@code true} if the referenced Type or Domain is part of the
	 * current DDL generation batch.
	 */
	public boolean containsTarget(final NamedTypeReferenceIdentity identity) {
		if (identity == null || inScopeTargets.isEmpty()) {
			return false;
		}
		final String targetSchema = identity.effectiveSchemaName() != null ? identity.effectiveSchemaName()
				: identity.writtenSchemaName();
		for (final NamedTypeReferenceIdentity candidate : inScopeTargets) {
			if (candidate.kind() != identity.kind()) {
				continue;
			}
			final String candidateSchema = candidate.effectiveSchemaName() != null ? candidate.effectiveSchemaName()
					: candidate.writtenSchemaName();
			if (equalsIgnoreCaseNullable(candidateSchema, targetSchema)
					&& equalsIgnoreCaseNullable(candidate.name(), identity.name())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Records a warning comment text in this scope.
	 *
	 * @return {@code true} if this warning has not been recorded yet in this scope
	 */
	public boolean recordWarning(final String warningText) {
		if (warningText == null || warningText.isBlank()) {
			return false;
		}
		return recordedWarnings.add(warningText);
	}

	/** Returns all warnings recorded so far as {@link SqlType#COMMENT} operations. */
	public List<SqlOperation> toWarningOperations() {
		if (recordedWarnings.isEmpty()) {
			return List.of();
		}
		return recordedWarnings.stream().map(text -> new SqlOperation(text, SqlType.COMMENT)).toList();
	}

	private static boolean equalsIgnoreCaseNullable(final String a, final String b) {
		if (a == null && b == null) {
			return true;
		}
		if (a == null || b == null) {
			return false;
		}
		return a.equalsIgnoreCase(b);
	}

	private static void collectTargets(final DbCommonObject<?> root,
			final Set<NamedTypeReferenceIdentity> targets) {
		if (root == null) {
			return;
		}
		if (root instanceof Catalog catalog) {
			for (final Schema schema : catalog.getSchemas()) {
				collectSchemaTargets(schema, targets);
			}
		} else if (root instanceof Schema schema) {
			collectSchemaTargets(schema, targets);
		} else if (root instanceof Type type) {
			addTypeTarget(type, targets);
		} else if (root instanceof Domain domain) {
			addDomainTarget(domain, targets);
		} else if (root instanceof DbObjectCollection<?> collection) {
			for (final DbObject<?> item : collection) {
				collectTargets(item, targets);
			}
		}
	}

	private static void collectSchemaTargets(final Schema schema,
			final Set<NamedTypeReferenceIdentity> targets) {
		for (final Type type : schema.getTypes()) {
			addTypeTarget(type, targets);
		}
		for (final Domain domain : schema.getDomains()) {
			addDomainTarget(domain, targets);
		}
	}

	private static void addTypeTarget(final Type type, final Set<NamedTypeReferenceIdentity> targets) {
		if (type.getName() == null || type.getName().isEmpty()) {
			return;
		}
		final Schema parent = type.getAncestor(Schema.class);
		final String schemaName = parent != null ? parent.getName() : type.getSchemaName();
		targets.add(new NamedTypeReferenceIdentity(NamedTypeReferenceKind.TYPE, schemaName, schemaName,
				type.getName(), null));
	}

	private static void addDomainTarget(final Domain domain, final Set<NamedTypeReferenceIdentity> targets) {
		if (domain.getName() == null || domain.getName().isEmpty()) {
			return;
		}
		final Schema parent = domain.getAncestor(Schema.class);
		final String schemaName = parent != null ? parent.getName() : domain.getSchemaName();
		targets.add(new NamedTypeReferenceIdentity(NamedTypeReferenceKind.DOMAIN, schemaName, schemaName,
				domain.getName(), null));
	}

	@Override
	public String toString() {
		return "DdlGenerationScope[targets=" + inScopeTargets.size() + ", warnings=" + recordedWarnings.size()
				+ ", batchManaged=" + batchManaged + ", options=" + Objects.toString(options) + "]";
	}
}
