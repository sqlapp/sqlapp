/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Severity;
import dev.sqlapp.util.CommonUtils;

/**
 * Shared resolution, inspection and canonical-comparison rules for named Type
 * and Domain references on {@link Column} and {@link TypeColumn}.
 */
final class NamedTypeReferences {

	private NamedTypeReferences() {
	}

	static DomainReferenceState domainState(final AbstractColumn<?> column) {
		if (column instanceof Column c) {
			return c.domainReferenceState();
		}
		if (column instanceof TypeColumn tc) {
			return tc.domainReferenceState();
		}
		return null;
	}

	static Schema ownerSchema(final AbstractColumn<?> column) {
		if (column instanceof Column c) {
			final Table table = c.getTable();
			return table == null ? null : table.getAncestor(Schema.class);
		}
		if (column instanceof TypeColumn tc) {
			final Type type = tc.getType();
			return type == null ? null : type.getAncestor(Schema.class);
		}
		return column.getAncestor(Schema.class);
	}

	static String ownerSchemaName(final AbstractColumn<?> column) {
		final Schema schema = ownerSchema(column);
		if (schema != null) {
			return schema.getName();
		}
		if (column instanceof Column c) {
			final Table table = c.getTable();
			return table != null ? table.getSchemaName() : c.getSchemaName();
		}
		if (column instanceof TypeColumn tc) {
			final Type type = tc.getType();
			return type != null ? type.getSchemaName() : tc.getSchemaName();
		}
		return column.getSchemaName();
	}

	static String ownerPath(final AbstractColumn<?> column) {
		final String schemaName = ownerSchemaName(column);
		final String colName = column.getName() == null ? "<unnamed>" : column.getName();
		if (column instanceof Column c) {
			final String tableName = c.getTableName();
			if (tableName != null) {
				return (schemaName == null ? "" : schemaName + ".") + tableName + "." + colName;
			}
		} else if (column instanceof TypeColumn tc) {
			final String typeName = tc.getTypeName();
			if (typeName != null) {
				return (schemaName == null ? "" : schemaName + ".") + typeName + "." + colName;
			}
		}
		return (schemaName == null ? "" : schemaName + ".") + colName;
	}

	static Dialect effectiveDialect(final AbstractColumn<?> column) {
		if (column.getDialect() != null) {
			return column.getDialect();
		}
		if (column instanceof Column c) {
			final Table table = c.getTable();
			if (table != null && table.getDialect() != null) {
				return table.getDialect();
			}
		} else if (column instanceof TypeColumn tc) {
			final Type type = tc.getType();
			if (type != null && type.getDialect() != null) {
				return type.getDialect();
			}
		}
		final Schema schema = ownerSchema(column);
		if (schema != null && schema.getDialect() != null) {
			return schema.getDialect();
		}
		final Catalog catalog = column.getAncestor(Catalog.class);
		return catalog == null ? null : catalog.getDialect();
	}

	static DomainReferenceSemantics dialectDefaultDomainSemantics(final AbstractColumn<?> column) {
		final Dialect dialect = effectiveDialect(column);
		return dialect == null ? null : dialect.getDefaultDomainReferenceSemantics();
	}

	static DomainReferenceSemantics effectiveDomainSemantics(final AbstractColumn<?> column,
			final DomainReferenceState state) {
		if (state == null) {
			return null;
		}
		if (state.getDomainReferenceSemantics() != null) {
			return state.getDomainReferenceSemantics();
		}
		return dialectDefaultDomainSemantics(column);
	}

	static Domain resolveDomainTarget(final AbstractColumn<?> column, final DomainReferenceState state) {
		if (state == null || state.getDomainName() == null || state.getDomainName().isEmpty()) {
			return null;
		}
		if (state.getDomainSchemaName() != null && state.getDomainSchemaName().isEmpty()) {
			return null;
		}
		final Schema targetSchema = resolveUniqueSchema(column, state.getDomainSchemaName());
		if (targetSchema == null) {
			return null;
		}
		final List<Domain> matches = targetSchema.getDomains().find(state.getDomainName());
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	static Type resolveTypeTarget(final AbstractColumn<?> column, final TypeStructure.NamedTypeName namedType) {
		if (namedType == null) {
			return null;
		}
		final Schema targetSchema = resolveUniqueSchema(column, namedType.schemaName());
		if (targetSchema == null) {
			return null;
		}
		final List<Type> matches = targetSchema.getTypes().find(namedType.name());
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	private static Schema resolveUniqueSchema(final AbstractColumn<?> column, final String writtenSchemaName) {
		final List<Schema> matches = findCandidateSchemas(column, writtenSchemaName);
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	private static List<Schema> findCandidateSchemas(final AbstractColumn<?> column, final String writtenSchemaName) {
		final Schema ancestorSchema = ownerSchema(column);
		if (writtenSchemaName == null) {
			return ancestorSchema == null ? List.of() : List.of(ancestorSchema);
		}
		final Catalog catalog = column.getAncestor(Catalog.class);
		if (catalog != null) {
			return catalog.getSchemas().find(writtenSchemaName);
		}
		if (ancestorSchema != null) {
			final boolean matches = ancestorSchema.isCaseSensitive()
					? CommonUtils.eq(ancestorSchema.getName(), writtenSchemaName)
					: CommonUtils.eqIgnoreCase(ancestorSchema.getName(), writtenSchemaName);
			if (matches) {
				return List.of(ancestorSchema);
			}
		}
		return List.of();
	}

	static NamedTypeReferenceResolution inspect(final AbstractColumn<?> column) {
		final TypeStructure structure = column.getTypeStructure();
		final boolean hasTypeRoot = structure != null && structure.kind() == TypeStructure.Kind.TYPE;
		final DomainReferenceState domainState = domainState(column);
		final boolean hasDomain = domainState != null && domainState.hasAnyDomainProperty();
		final DomainReferenceSemantics explicitSemantics = domainState == null ? null
				: domainState.getDomainReferenceSemantics();

		if (!hasTypeRoot && !hasDomain) {
			return NamedTypeReferenceResolution.notApplicable();
		}

		final String ownerPath = ownerPath(column);
		final String ownerSchemaName = ownerSchemaName(column);
		final List<NamedTypeReferenceDiagnostic> diagnostics = new ArrayList<>();

		if (hasTypeRoot && hasDomain) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.CONFLICTING_BINDING, ownerPath,
					NamedTypeReferenceKind.TYPE, structure.namedType().schemaName(),
					structure.namedType().schemaName() != null ? structure.namedType().schemaName() : ownerSchemaName,
					structure.namedType().name(),
					"Column cannot simultaneously bind a root TYPE (" + structure + ") and a Domain ("
							+ domainState.getDomainName() + ")",
					List.of()));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, null, null, null, null, List.of(),
					diagnostics);
		}

		if (hasTypeRoot) {
			final TypeStructure.NamedTypeName namedType = structure.namedType();
			final String writtenSchema = namedType.schemaName();
			final String effectiveSchema = writtenSchema != null ? writtenSchema : ownerSchemaName;
			final NamedTypeReferenceIdentity identity = new NamedTypeReferenceIdentity(NamedTypeReferenceKind.TYPE,
					writtenSchema, effectiveSchema, namedType.name(), null);

			if (explicitSemantics == DomainReferenceSemantics.ASSOCIATION) {
				diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.CONFLICTING_USAGE_SEMANTICS,
						ownerPath, NamedTypeReferenceKind.TYPE, writtenSchema, effectiveSchema, namedType.name(),
						"TYPE root inherently has TYPE_NAME semantics and cannot request ASSOCIATION", List.of()));
				return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, identity, null, null, null,
						List.of(), diagnostics);
			}
			return resolveAgainstModel(column, identity, DomainReferenceSemantics.TYPE_NAME, diagnostics);
		}

		// Domain binding
		final String domainName = domainState.getDomainName();
		final String writtenSchema = domainState.getDomainSchemaName();
		final String componentName = domainState.getDomainColumnName();
		final String effectiveSchema = writtenSchema != null ? writtenSchema : ownerSchemaName;

		if (domainName == null || domainName.isEmpty()) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.INCOMPLETE_DOMAIN_BINDING, ownerPath,
					NamedTypeReferenceKind.DOMAIN, writtenSchema, effectiveSchema, domainName,
					"Domain binding requires a nonempty domainName", List.of()));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, null, null, null, null, List.of(),
					diagnostics);
		}
		if (writtenSchema != null && writtenSchema.isEmpty()) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.INCOMPLETE_DOMAIN_BINDING, ownerPath,
					NamedTypeReferenceKind.DOMAIN, writtenSchema, effectiveSchema, domainName,
					"Domain schema name cannot be empty", List.of()));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, null, null, null, null, List.of(),
					diagnostics);
		}
		final NamedTypeReferenceIdentity identity = new NamedTypeReferenceIdentity(NamedTypeReferenceKind.DOMAIN,
				writtenSchema, effectiveSchema, domainName, componentName);

		final DomainReferenceSemantics dialectDefault = dialectDefaultDomainSemantics(column);
		if (explicitSemantics != null && dialectDefault != null && explicitSemantics != dialectDefault) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.CONFLICTING_USAGE_SEMANTICS,
					ownerPath, NamedTypeReferenceKind.DOMAIN, writtenSchema, effectiveSchema, domainName,
					"Explicit DomainReferenceSemantics " + explicitSemantics + " conflicts with dialect default "
							+ dialectDefault,
					List.of()));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, identity, null, null, null,
					List.of(), diagnostics);
		}
		final DomainReferenceSemantics effectiveSemantics = explicitSemantics != null ? explicitSemantics
				: dialectDefault;
		if (effectiveSemantics == null) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.INFO, Code.UNKNOWN_USAGE_SEMANTICS, ownerPath,
					NamedTypeReferenceKind.DOMAIN, writtenSchema, effectiveSchema, domainName,
					"Domain usage semantics are unknown; raw physical properties are preserved", List.of()));
		}
		return resolveAgainstModel(column, identity, effectiveSemantics, diagnostics);
	}

	private static NamedTypeReferenceResolution resolveAgainstModel(final AbstractColumn<?> column,
			final NamedTypeReferenceIdentity identity, final DomainReferenceSemantics effectiveSemantics,
			final List<NamedTypeReferenceDiagnostic> diagnostics) {
		final String ownerPath = ownerPath(column);
		if (identity.effectiveSchemaName() == null && ownerSchema(column) == null) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.WARNING, Code.MISSING_EFFECTIVE_SCHEMA, ownerPath,
					identity.kind(), identity.writtenSchemaName(), null, identity.name(),
					"Reference has no effective schema because its owner is detached and schema was omitted",
					List.of()));
			appendNativeNameMismatchIfNeeded(column, identity, effectiveSemantics, ownerPath, diagnostics);
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.UNRESOLVED, identity, effectiveSemantics,
					null, null, List.of(), diagnostics);
		}

		final List<Schema> schemaMatches = findCandidateSchemas(column, identity.writtenSchemaName());
		if (schemaMatches.size() > 1) {
			final List<String> names = schemaMatches.stream().map(Schema::getName).toList();
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.AMBIGUOUS_SCHEMA, ownerPath,
					identity.kind(), identity.writtenSchemaName(), identity.effectiveSchemaName(), identity.name(),
					"Schema name '" + identity.writtenSchemaName() + "' matches multiple schemas: " + names, names));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.AMBIGUOUS, identity, effectiveSemantics,
					null, null, List.of(), diagnostics);
		}
		if (schemaMatches.isEmpty()) {
			final List<String> suggestions = otherSchemaSuggestions(column, identity);
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.WARNING, Code.UNRESOLVED, ownerPath,
					identity.kind(), identity.writtenSchemaName(), identity.effectiveSchemaName(), identity.name(),
					"Target schema '" + identity.effectiveSchemaName() + "' is not present in the model", suggestions));
			appendNativeNameMismatchIfNeeded(column, identity, effectiveSemantics, ownerPath, diagnostics);
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.UNRESOLVED, identity, effectiveSemantics,
					null, null, List.of(), diagnostics);
		}

		final Schema targetSchema = schemaMatches.getFirst();
		final List<? extends AbstractSchemaObject<?>> targetMatches = identity.kind() == NamedTypeReferenceKind.TYPE
				? targetSchema.getTypes().find(identity.name())
				: targetSchema.getDomains().find(identity.name());

		if (targetMatches.size() > 1) {
			final List<String> names = targetMatches.stream()
					.map(o -> targetSchema.getName() + "." + o.getName()).toList();
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.AMBIGUOUS_TARGET, ownerPath,
					identity.kind(), identity.writtenSchemaName(), targetSchema.getName(), identity.name(),
					identity.kind() + " '" + identity.name() + "' matches multiple objects in schema '"
							+ targetSchema.getName() + "': " + names,
					names));
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.AMBIGUOUS, identity, effectiveSemantics,
					null, null, new ArrayList<>(targetMatches), diagnostics);
		}
		if (targetMatches.isEmpty()) {
			final List<String> suggestions = otherSchemaSuggestions(column, identity);
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.WARNING, Code.UNRESOLVED, ownerPath,
					identity.kind(), identity.writtenSchemaName(), targetSchema.getName(), identity.name(),
					identity.kind() + " '" + identity.name() + "' was not found in schema '" + targetSchema.getName()
							+ "'",
					suggestions));
			appendNativeNameMismatchIfNeeded(column, identity, effectiveSemantics, ownerPath, diagnostics);
			return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.UNRESOLVED, identity, effectiveSemantics,
					null, null, List.of(), diagnostics);
		}

		final AbstractSchemaObject<?> target = targetMatches.getFirst();
		DomainColumn targetComponent = null;
		if (identity.kind() == NamedTypeReferenceKind.DOMAIN && identity.componentName() != null) {
			final Domain domain = (Domain) target;
			final boolean singleColumnSelfRef = domain.getColumns().isEmpty()
					&& (identity.componentName().equalsIgnoreCase(domain.getName())
							|| "VALUE".equalsIgnoreCase(identity.componentName()));
			if (!singleColumnSelfRef) {
				final List<DomainColumn> compMatches = domain.getColumns().find(identity.componentName());
				if (compMatches.isEmpty()) {
					diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.INVALID_DOMAIN_COMPONENT,
							ownerPath, identity.kind(), identity.writtenSchemaName(), targetSchema.getName(),
							identity.name(),
							"Domain component '" + identity.componentName() + "' was not found in Domain '"
									+ domain.getName() + "'",
							List.of()));
					return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.INVALID, identity,
							effectiveSemantics, target, null, List.of(target), diagnostics);
				}
				if (compMatches.size() > 1) {
					final List<String> names = compMatches.stream().map(DomainColumn::getName).toList();
					diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.ERROR, Code.AMBIGUOUS_DOMAIN_COMPONENT,
							ownerPath, identity.kind(), identity.writtenSchemaName(), targetSchema.getName(),
							identity.name(),
							"Domain component '" + identity.componentName() + "' is ambiguous in Domain '"
									+ domain.getName() + "': " + names,
							names));
					return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.AMBIGUOUS, identity,
							effectiveSemantics, target, null, List.of(target), diagnostics);
				}
				targetComponent = compMatches.getFirst();
			}
		}

		// Advisory when owning Type retains an authoritative definition alongside
		// supplemental typed attributes.
		if (column instanceof TypeColumn tc && tc.getType() != null && !CommonUtils.isEmpty(tc.getType().getDefinition())) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.WARNING, Code.DEFINITION_AUTHORITY, ownerPath,
					identity.kind(), identity.writtenSchemaName(), targetSchema.getName(), identity.name(),
					"Owning Type '" + tc.getType().getName()
							+ "' retains an authoritative definition; typed attribute changes or renames do not rewrite that definition",
					List.of()));
		}
		appendNativeNameMismatchIfNeeded(column, identity, effectiveSemantics, ownerPath, diagnostics);

		// Check non-canonical properties advisory for TYPE_NAME bindings
		if (effectiveSemantics == DomainReferenceSemantics.TYPE_NAME) {
			final DataType canonicalType = canonicalDataType(identity.kind());
			if (column.getDataType() != canonicalType || column.getLength() != null || column.getOctetLength() != null
					|| column.getScale() != null) {
				diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.INFO, Code.NONCANONICAL_PROPERTIES, ownerPath,
						identity.kind(), identity.writtenSchemaName(), targetSchema.getName(), identity.name(),
						"Column has noncanonical physical properties for a TYPE_NAME binding (canonical dataType="
								+ canonicalType + ", length/octetLength/scale=null)",
						List.of()));
			}
		}

		return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.RESOLVED, identity, effectiveSemantics, target,
				targetComponent, List.of(target), diagnostics);
	}

	private static List<String> otherSchemaSuggestions(final AbstractColumn<?> column,
			final NamedTypeReferenceIdentity identity) {
		final Catalog catalog = column.getAncestor(Catalog.class);
		if (catalog == null) {
			return List.of();
		}
		final List<String> suggestions = new ArrayList<>();
		for (final Schema s : catalog.getSchemas()) {
			if (CommonUtils.eq(s.getName(), identity.effectiveSchemaName())) {
				continue;
			}
			final List<? extends AbstractSchemaObject<?>> matches = identity.kind() == NamedTypeReferenceKind.TYPE
					? s.getTypes().find(identity.name())
					: s.getDomains().find(identity.name());
			for (final AbstractSchemaObject<?> match : matches) {
				suggestions.add(s.getName() + "." + match.getName());
			}
		}
		return suggestions;
	}

	static List<NamedTypeReferenceResolution> inspectAll(final DbCommonObject<?> root) {
		if (root == null) {
			return List.of();
		}
		final List<NamedTypeReferenceResolution> results = new ArrayList<>();
		if (root instanceof AbstractColumn<?> col) {
			final NamedTypeReferenceResolution res = inspect(col);
			if (res.status() != NamedTypeReferenceStatus.NOT_APPLICABLE) {
				results.add(res);
			}
		} else if (root instanceof Table table) {
			for (final Column col : table.getColumns()) {
				final NamedTypeReferenceResolution res = inspect(col);
				if (res.status() != NamedTypeReferenceStatus.NOT_APPLICABLE) {
					results.add(res);
				}
			}
		} else if (root instanceof Type type) {
			for (final TypeColumn col : type.getColumns()) {
				final NamedTypeReferenceResolution res = inspect(col);
				if (res.status() != NamedTypeReferenceStatus.NOT_APPLICABLE) {
					results.add(res);
				}
			}
		} else if (root instanceof Schema schema) {
			for (final Type type : schema.getTypes()) {
				results.addAll(inspectAll(type));
			}
			for (final Table table : schema.getTables()) {
				results.addAll(inspectAll(table));
			}
		} else if (root instanceof Catalog catalog) {
			for (final Schema schema : catalog.getSchemas()) {
				results.addAll(inspectAll(schema));
			}
		}
		return results;
	}

	static DataType canonicalDataType(final NamedTypeReferenceKind kind) {
		return kind == NamedTypeReferenceKind.TYPE ? DataType.OTHER : DataType.DOMAIN;
	}

	/**
	 * Returns true if both columns hold valid TYPE_NAME bindings so that semantic
	 * comparison projects DATA_TYPE/LENGTH/OCTET_LENGTH/SCALE canonically and
	 * excludes DATA_TYPE_NAME.
	 */
	static boolean usesCanonicalTypeNameProjection(final AbstractColumn<?> a, final AbstractColumn<?> b) {
		final NamedTypeReferenceResolution ra = inspect(a);
		final NamedTypeReferenceResolution rb = inspect(b);
		return ra.isValidBinding() && rb.isValidBinding()
				&& ra.effectiveSemantics() == DomainReferenceSemantics.TYPE_NAME
				&& rb.effectiveSemantics() == DomainReferenceSemantics.TYPE_NAME;
	}

	static boolean typeStructureNormalizedEquals(final AbstractColumn<?> a, final AbstractColumn<?> b) {
		final TypeStructure sa = a.getTypeStructure();
		final TypeStructure sb = b.getTypeStructure();
		if (sa == null && sb == null) {
			return true;
		}
		if (sa == null || sb == null) {
			return false;
		}
		if (sa.kind() == TypeStructure.Kind.TYPE && sb.kind() == TypeStructure.Kind.TYPE) {
			final NamedTypeReferenceResolution ra = inspect(a);
			final NamedTypeReferenceResolution rb = inspect(b);
			if (ra.isValidBinding() && rb.isValidBinding()) {
				return identitiesEqual(a, ra.identity(), b, rb.identity());
			}
		}
		return Objects.equals(sa, sb);
	}

	static <T extends AbstractColumn<T>> boolean domainBindingEquals(final T a, final T b,
			final EqualsHandler equalsHandler) {
		final DomainReferenceState sa = domainState(a);
		final DomainReferenceState sb = domainState(b);
		if (sa == null && sb == null) {
			return true;
		}
		final NamedTypeReferenceResolution ra = inspect(a);
		final NamedTypeReferenceResolution rb = inspect(b);
		final boolean aValidDomain = ra.isValidBinding() && ra.identity().kind() == NamedTypeReferenceKind.DOMAIN;
		final boolean bValidDomain = rb.isValidBinding() && rb.identity().kind() == NamedTypeReferenceKind.DOMAIN;
		if (aValidDomain && bValidDomain) {
			// Two known conflicting modes differ; unknown/known alone is not a mode difference.
			if (ra.effectiveSemantics() != null && rb.effectiveSemantics() != null
					&& ra.effectiveSemantics() != rb.effectiveSemantics()) {
				if (!a.equals("domainReferenceSemantics", b, ra.effectiveSemantics(), rb.effectiveSemantics(),
						equalsHandler)) {
					return false;
				}
			}
			if (!a.equals("domainName", b, ra.identity().name(), rb.identity().name(), equalsHandler)) {
				return false;
			}
			final boolean schemaEq = effectiveSchemasEqual(a, ra.identity(), b, rb.identity());
			if (!a.equals("domainSchemaName", b, effectiveOrWrittenSchema(a, ra.identity()),
					effectiveOrWrittenSchema(b, rb.identity()), equalsHandler, () -> schemaEq)) {
				return false;
			}
			return a.equals("domainColumnName", b, sa.getDomainColumnName(a), sb.getDomainColumnName(b), equalsHandler);
		}
		// Fallback to raw property comparison for native-only / invalid / conflicting
		// bindings so repair differences remain visible.
		final String aName = sa == null ? null : sa.getDomainName();
		final String bName = sb == null ? null : sb.getDomainName();
		final String aSchema = sa == null ? null : sa.getDomainSchemaName();
		final String bSchema = sb == null ? null : sb.getDomainSchemaName();
		final String aCol = sa == null ? null : sa.getDomainColumnName();
		final String bCol = sb == null ? null : sb.getDomainColumnName();
		final DomainReferenceSemantics aSem = sa == null ? null : sa.getDomainReferenceSemantics();
		final DomainReferenceSemantics bSem = sb == null ? null : sb.getDomainReferenceSemantics();
		if (!a.equals("domainName", b, aName, bName, equalsHandler)) {
			return false;
		}
		if (!a.equals("domainSchemaName", b, aSchema, bSchema, equalsHandler)) {
			return false;
		}
		if (!a.equals("domainColumnName", b, aCol, bCol, equalsHandler)) {
			return false;
		}
		if (aSem != null && bSem != null && aSem != bSem) {
			return a.equals("domainReferenceSemantics", b, aSem, bSem, equalsHandler);
		}
		return true;
	}

	private static boolean identitiesEqual(final AbstractColumn<?> a, final NamedTypeReferenceIdentity ia,
			final AbstractColumn<?> b, final NamedTypeReferenceIdentity ib) {
		if (ia.kind() != ib.kind()) {
			return false;
		}
		if (!Objects.equals(ia.name(), ib.name())) {
			return false;
		}
		return effectiveSchemasEqual(a, ia, b, ib);
	}

	private static boolean effectiveSchemasEqual(final AbstractColumn<?> a, final NamedTypeReferenceIdentity ia,
			final AbstractColumn<?> b, final NamedTypeReferenceIdentity ib) {
		final String aOwner = ownerSchemaName(a);
		final String bOwner = ownerSchemaName(b);
		// For detached owners of unknown schema, do not invent equivalence between
		// omitted and explicit schemas.
		if (ia.writtenSchemaName() == null && aOwner == null) {
			return ib.writtenSchemaName() == null && bOwner == null;
		}
		if (ib.writtenSchemaName() == null && bOwner == null) {
			return false;
		}
		final String aEff = ia.writtenSchemaName() != null ? ia.writtenSchemaName() : aOwner;
		final String bEff = ib.writtenSchemaName() != null ? ib.writtenSchemaName() : bOwner;
		return Objects.equals(aEff, bEff);
	}

	private static String effectiveOrWrittenSchema(final AbstractColumn<?> col, final NamedTypeReferenceIdentity id) {
		if (id.writtenSchemaName() != null) {
			return id.writtenSchemaName();
		}
		return ownerSchemaName(col);
	}

	private static void appendNativeNameMismatchIfNeeded(final AbstractColumn<?> column,
			final NamedTypeReferenceIdentity identity, final DomainReferenceSemantics effectiveSemantics,
			final String ownerPath, final List<NamedTypeReferenceDiagnostic> diagnostics) {
		if (effectiveSemantics != DomainReferenceSemantics.TYPE_NAME) {
			return;
		}
		final String raw = column.getDataTypeName();
		if (raw == null || raw.isBlank()) {
			return;
		}
		String normalized = raw.trim();
		while (normalized.endsWith("[]")) {
			normalized = normalized.substring(0, normalized.length() - 2).trim();
		}
		if (normalized.isEmpty()) {
			return;
		}
		final String upper = normalized.toUpperCase(java.util.Locale.ROOT);
		if ("DOMAIN".equals(upper) || "STRUCT".equals(upper) || "OTHER".equals(upper)
				|| "USER-DEFINED".equals(upper) || "ENUM".equals(upper)) {
			return;
		}
		final String[] parts = splitQualifiedIdentifier(normalized);
		final String rawName = stripQuotes(parts[parts.length - 1]);
		final String rawSchema = parts.length >= 2 ? stripQuotes(parts[parts.length - 2]) : null;
		final boolean nameMatches = rawName.equalsIgnoreCase(identity.name());
		boolean schemaMatches = true;
		if (rawSchema != null) {
			final String expectedSchema = identity.effectiveSchemaName() != null ? identity.effectiveSchemaName()
					: identity.writtenSchemaName();
			schemaMatches = expectedSchema == null || rawSchema.equalsIgnoreCase(expectedSchema);
		}
		if (!nameMatches || !schemaMatches) {
			diagnostics.add(new NamedTypeReferenceDiagnostic(Severity.WARNING, Code.NATIVE_NAME_MISMATCH, ownerPath,
					identity.kind(), identity.writtenSchemaName(), identity.effectiveSchemaName(), identity.name(),
					"Column dataTypeName '" + raw + "' does not match bound " + identity.kind() + " '"
							+ identity.qualifiedName() + "'; typed identity takes precedence",
					List.of()));
		}
	}

	private static String[] splitQualifiedIdentifier(final String text) {
		final List<String> parts = new ArrayList<>();
		final StringBuilder current = new StringBuilder();
		boolean inQuote = false;
		char quoteChar = 0;
		for (int i = 0; i < text.length(); i++) {
			final char ch = text.charAt(i);
			if (inQuote) {
				current.append(ch);
				if (ch == quoteChar) {
					if (i + 1 < text.length() && text.charAt(i + 1) == quoteChar) {
						current.append(text.charAt(++i));
					} else {
						inQuote = false;
					}
				}
			} else if (ch == '"' || ch == '`') {
				inQuote = true;
				quoteChar = ch;
				current.append(ch);
			} else if (ch == '.') {
				parts.add(current.toString().trim());
				current.setLength(0);
			} else {
				current.append(ch);
			}
		}
		parts.add(current.toString().trim());
		return parts.toArray(String[]::new);
	}

	private static String stripQuotes(final String identifier) {
		if (identifier.length() >= 2) {
			final char first = identifier.charAt(0);
			final char last = identifier.charAt(identifier.length() - 1);
			if ((first == '"' && last == '"') || (first == '`' && last == '`')) {
				final String inner = identifier.substring(1, identifier.length() - 1);
				return first == '"' ? inner.replace("\"\"", "\"") : inner.replace("``", "`");
			}
		}
		return identifier;
	}
}
