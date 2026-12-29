/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.List;
import java.util.function.Consumer;

import dev.sqlapp.util.CommonUtils;

/**
 * Keeps the objects that name a table, column or schema, rather than hold it,
 * naming it after a rename: object, column, routine and schema privileges, and
 * projections. A database keeps these with the renamed object.
 * <p>
 * Synonyms are left out on purpose: a database resolves a synonym by name, so
 * renaming its target does not change it.
 */
final class NamedReferenceRenames {

	private NamedReferenceRenames() {
	}

	/**
	 * Called before a column of {@code table} gets its new name. The column
	 * references of projections are added to {@code references}, for the column to
	 * bind and renew with its other references.
	 */
	static void columnRenamed(final Table table, final String originalName, final String name,
			final List<ReferenceColumnCollection> references) {
		final String schemaName = table.getSchemaName();
		final String tableName = table.getName();
		final Catalog catalog = table.getAncestor(Catalog.class);
		if (catalog != null) {
			for (final ColumnPrivilege privilege : catalog.getColumnPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), schemaName)
						&& CommonUtils.eq(privilege.getTableName(), tableName)
						&& CommonUtils.eq(privilege.getColumnName(), originalName)) {
					privilege.setColumnName(name);
				}
			}
		}
		forEachProjection(table, projection -> {
			references.add(projection.getColumns());
			references.add(projection.getSortColumns());
		});
	}

	/** Called before {@code table} gets its new name. */
	static void tableRenamed(final Table table, final String originalName, final String name) {
		final String schemaName = table.getSchemaName();
		final Catalog catalog = table.getAncestor(Catalog.class);
		if (catalog != null) {
			for (final ObjectPrivilege privilege : catalog.getObjectPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), schemaName)
						&& CommonUtils.eq(privilege.getObjectName(), originalName)) {
					privilege.setObjectName(name);
				}
			}
			for (final ColumnPrivilege privilege : catalog.getColumnPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), schemaName)
						&& CommonUtils.eq(privilege.getTableName(), originalName)) {
					privilege.setTableName(name);
				}
			}
		}
		forEachProjection(table, projection -> projection.setTableName(name));
	}

	/** Called before {@code schema} gets its new name. */
	static void schemaRenamed(final Schema schema, final String originalName, final String name) {
		final Catalog catalog = schema.getAncestor(Catalog.class);
		if (catalog != null) {
			for (final ObjectPrivilege privilege : catalog.getObjectPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), originalName)) {
					privilege.setSchemaName(name);
				}
			}
			for (final ColumnPrivilege privilege : catalog.getColumnPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), originalName)) {
					privilege.setSchemaName(name);
				}
			}
			for (final RoutinePrivilege privilege : catalog.getRoutinePrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), originalName)) {
					privilege.setSchemaName(name);
				}
			}
			for (final SchemaPrivilege privilege : catalog.getSchemaPrivileges()) {
				if (CommonUtils.eq(privilege.getSchemaName(), originalName)) {
					privilege.setSchemaName(name);
				}
			}
		}
		for (final Schema owner : schemas(schema)) {
			for (final Projection projection : owner.getProjections()) {
				if (CommonUtils.eq(projection.getTableSchemaName(), originalName)) {
					projection.setTableSchemaName(name);
				}
			}
			forEachNamedTypeColumn(owner, col -> {
				final TypeStructure structure = col.getTypeStructure();
				if (structure != null && structure.kind() == TypeStructure.Kind.TYPE
						&& schemaMatches(owner, structure.namedType().schemaName(), originalName)) {
					col.setTypeStructure(TypeStructure.namedType(name, structure.namedType().name()));
				}
				final DomainReferenceState domain = NamedTypeReferences.domainState(col);
				if (domain != null && domain.getDomainSchemaName() != null
						&& schemaMatches(owner, domain.getDomainSchemaName(), originalName)) {
					domain.rewriteIdentity(name, domain.getDomainName());
				}
			});
		}
	}

	/** Called before {@code type} gets its new name. */
	static void typeRenamed(final Type type, final String originalName, final String name) {
		final Schema typeSchema = type.getAncestor(Schema.class);
		final String targetSchemaName = type.getSchemaName();
		final boolean caseSensitive = typeSchema == null || typeSchema.getTypes().isCaseSensitive();
		for (final Schema owner : schemas(typeSchema)) {
			forEachNamedTypeColumn(owner, col -> {
				final TypeStructure structure = col.getTypeStructure();
				if (structure == null || structure.kind() != TypeStructure.Kind.TYPE) {
					return;
				}
				final String writtenSchema = structure.namedType().schemaName();
				final String effectiveSchema = writtenSchema == null ? owner.getName() : writtenSchema;
				if (schemaMatches(owner, effectiveSchema, targetSchemaName)
						&& nameMatches(structure.namedType().name(), originalName, caseSensitive)) {
					col.setTypeStructure(TypeStructure.namedType(writtenSchema, name));
				}
			});
		}
	}

	/** Called before {@code domain} gets its new name. */
	static void domainRenamed(final Domain domain, final String originalName, final String name) {
		final Schema domainSchema = domain.getAncestor(Schema.class);
		final String targetSchemaName = domain.getSchemaName();
		final boolean caseSensitive = domainSchema == null || domainSchema.getDomains().isCaseSensitive();
		for (final Schema owner : schemas(domainSchema)) {
			forEachNamedTypeColumn(owner, col -> {
				final DomainReferenceState state = NamedTypeReferences.domainState(col);
				if (state == null || state.getDomainName() == null) {
					return;
				}
				final String writtenSchema = state.getDomainSchemaName();
				final String effectiveSchema = writtenSchema == null ? owner.getName() : writtenSchema;
				if (schemaMatches(owner, effectiveSchema, targetSchemaName)
						&& nameMatches(state.getDomainName(), originalName, caseSensitive)) {
					state.rewriteIdentity(writtenSchema, name);
					if (domain.getColumns().isEmpty() && state.getDomainColumnName() != null
							&& nameMatches(state.getDomainColumnName(), originalName, caseSensitive)) {
						state.setDomainColumnName(name);
					}
				}
			});
		}
	}

	/** Called before {@code domainColumn} gets its new name. */
	static void domainColumnRenamed(final DomainColumn domainColumn, final String originalName, final String name) {
		final Domain domain = domainColumn.getAncestor(Domain.class);
		if (domain == null) {
			return;
		}
		final Schema domainSchema = domain.getAncestor(Schema.class);
		final String targetSchemaName = domain.getSchemaName();
		final String targetDomainName = domain.getName();
		final boolean domainCaseSensitive = domainSchema == null || domainSchema.getDomains().isCaseSensitive();
		final boolean colCaseSensitive = domain.getColumns().isCaseSensitive();
		for (final Schema owner : schemas(domainSchema)) {
			forEachNamedTypeColumn(owner, col -> {
				final DomainReferenceState state = NamedTypeReferences.domainState(col);
				if (state == null || state.getDomainName() == null || state.getDomainColumnName() == null) {
					return;
				}
				final String writtenSchema = state.getDomainSchemaName();
				final String effectiveSchema = writtenSchema == null ? owner.getName() : writtenSchema;
				if (schemaMatches(owner, effectiveSchema, targetSchemaName)
						&& nameMatches(state.getDomainName(), targetDomainName, domainCaseSensitive)
						&& nameMatches(state.getDomainColumnName(), originalName, colCaseSensitive)) {
					state.setDomainColumnName(name);
				}
			});
		}
	}

	private static void forEachNamedTypeColumn(final Schema owner, final Consumer<AbstractColumn<?>> consumer) {
		for (final Table table : owner.getTables()) {
			for (final Column column : table.getColumns()) {
				consumer.accept(column);
			}
		}
		for (final Type type : owner.getTypes()) {
			for (final TypeColumn column : type.getColumns()) {
				consumer.accept(column);
			}
		}
	}

	private static boolean schemaMatches(final Schema context, final String candidate, final String target) {
		final Catalog catalog = context == null ? null : context.getAncestor(Catalog.class);
		final boolean caseSensitive = catalog != null ? catalog.getSchemas().isCaseSensitive()
				: (context == null || context.isCaseSensitive());
		return nameMatches(candidate, target, caseSensitive);
	}

	private static boolean nameMatches(final String candidate, final String target, final boolean caseSensitive) {
		return caseSensitive ? CommonUtils.eq(candidate, target) : CommonUtils.eqIgnoreCase(candidate, target);
	}

	/**
	 * Visits the projections of {@code table}: those that name it, with its schema
	 * or, without one, from its schema.
	 */
	private static void forEachProjection(final Table table, final Consumer<Projection> consumer) {
		final Schema tableSchema = table.getAncestor(Schema.class);
		for (final Schema owner : schemas(tableSchema)) {
			for (final Projection projection : owner.getProjections()) {
				if (!CommonUtils.eq(projection.getTableName(), table.getName())) {
					continue;
				}
				final String schemaName = projection.getTableSchemaName() == null ? owner.getName()
						: projection.getTableSchemaName();
				if (CommonUtils.eq(schemaName, table.getSchemaName())) {
					consumer.accept(projection);
				}
			}
		}
	}

	private static List<Schema> schemas(final Schema schema) {
		if (schema == null) {
			return List.of();
		}
		final Catalog catalog = schema.getAncestor(Catalog.class);
		return catalog == null ? List.of(schema) : catalog.getSchemas();
	}
}
