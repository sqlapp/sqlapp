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
		}
	}

	/**
	 * Visits the projections of {@code table}: those that name it, with its
	 * schema or, without one, from its schema.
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
