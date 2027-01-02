/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/** HANA column DDL uses parenthesized column lists and standalone RENAME. */
public class SapHanaAlterTableFactory extends AbstractAlterTableFactory<SapHanaSqlBuilder> {

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final Table original = difference.getOriginal(Table.class);
		final Table target = difference.getTarget(Table.class);
		if ((!original.getDefinition().isEmpty() || !target.getDefinition().isEmpty()
				|| "DEFINITION".equals(original.getSpecifics().get("PARTITIONING_REPRESENTATION"))
				|| "DEFINITION".equals(target.getSpecifics().get("PARTITIONING_REPRESENTATION")))
				&& !difference.getProperties().isEmpty())
			throw new IllegalArgumentException(
					"Definition-backed SAP HANA tables require explicit migration DDL: " + target.getName());
		for (var column : target.getColumns()) {
			var previous = original.getColumns().get(column.getName());
			if ((previous == null && column.getSpecifics().get("LOAD_UNIT") != null) || previous != null && !CommonUtils
					.eq(previous.getSpecifics().get("LOAD_UNIT"), column.getSpecifics().get("LOAD_UNIT")))
				throw new IllegalArgumentException(
						"SAP HANA column load unit changes require explicit migration DDL: " + column.getName());
		}
		if (!CommonUtils.eq(original.getPartitioning(), target.getPartitioning())
				|| !CommonUtils.eq(original.getSpecifics().get("LOAD_UNIT"), target.getSpecifics().get("LOAD_UNIT"))
				|| original.getTableDataStoreType() != target.getTableDataStoreType()) {
			throw new IllegalArgumentException(
					"SAP HANA partitioning/storage changes require explicit migration DDL: " + target.getName());
		}
		final boolean renamed = !CommonUtils.eq(original.getName(), target.getName());
		final boolean moved = !CommonUtils.eq(original.getSchemaName(), target.getSchemaName());
		if (moved && !getOptions().isDecorateSchemaName()) {
			throw new IllegalArgumentException(
					"SAP HANA schema moves require decorateSchemaName=true so subsequent operations address the target schema");
		}
		final List<SqlOperation> result = super.createDiffSql(difference);
		addMaskModeChange(original, target, result);
		if (renamed || moved) {
			final SapHanaSqlBuilder builder = createSqlBuilder();
			builder.rename().table().name(original, moved || getOptions().isDecorateSchemaName()).to().name(target,
					moved || getOptions().isDecorateSchemaName());
			final SqlOperation operation = createOperation(builder.toString(), SqlType.ALTER, original, target);
			if (renamed) {
				// The shared planner emits the table rename first; retain its ordering.
				result.set(0, operation);
			} else {
				result.add(0, operation);
			}
		}
		return result;
	}

	/** All masks of a table share one mode, so changing it replaces them. */
	private void addMaskModeChange(final Table original, final Table target, final List<SqlOperation> result) {
		if (!isMaskModeChanged(original, target))
			return;
		final List<Column> kept = SapHanaMasks.maskedColumns(target).stream()
				.filter(column -> isMaskKept(original, column)).toList();
		if (!kept.isEmpty()) {
			final SapHanaSqlBuilder builder = createSqlBuilder();
			addAlterTable(target, builder);
			builder.drop().space()._add("MASK (");
			for (int i = 0; i < kept.size(); i++)
				builder.comma(i > 0).name(kept.get(i));
			builder._add(")");
			add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
		final SapHanaSqlBuilder builder = createSqlBuilder();
		addAlterTable(target, builder);
		builder.add().space();
		SapHanaMasks.appendMasks(target, SapHanaMasks.maskedColumns(target), builder);
		add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
	}

	private static boolean isMaskKept(final Table original, final Column column) {
		final Column previous = original.getColumns().get(column.getName());
		return previous != null && SapHanaMasks.isMasked(previous);
	}

	private static boolean isMaskModeChanged(final Table original, final Table target) {
		return !SapHanaMasks.maskedColumns(original).isEmpty() && !SapHanaMasks.maskedColumns(target).isEmpty()
				&& SapHanaMasks.isSessionUser(original) != SapHanaMasks.isSessionUser(target);
	}

	private void addMask(final Table table, final Column oldColumn, final Column column,
			final List<SqlOperation> result) {
		final SapHanaSqlBuilder builder = createSqlBuilder();
		addAlterTable(table, builder);
		if (oldColumn != null && SapHanaMasks.isMasked(oldColumn)) {
			builder.alter().space();
			SapHanaMasks.appendMaskList(List.of(column), builder);
		} else {
			builder.add().space();
			SapHanaMasks.appendMasks(table, List.of(column), builder);
		}
		add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
	}

	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getTarget(Column.class);
		final SapHanaSqlBuilder builder = createSqlBuilder();
		addAlterTable(table, builder);
		builder.add().space()._add("(").name(column).space()
				.definition(column, getTableOptions().getWithColumnRemarks().test(column))._add(")");
		add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
		if (SapHanaMasks.isMasked(column) && !isMaskModeChanged(originalTable, table))
			addMask(table, null, column, result);
	}

	@Override
	protected void addDeleteColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getOriginal(Column.class);
		final SapHanaSqlBuilder builder = createSqlBuilder();
		addAlterTable(table, builder);
		builder.drop().space()._add("(").name(column)._add(")");
		add(result, createOperation(builder.toString(), SqlType.ALTER, column));
	}

	@Override
	protected void addAlterColumn(final Table originalTable, final Table table, final Column oldColumn,
			final Column column, final DbObjectDifference diff, final List<SqlOperation> result) {
		if (oldColumn.isIdentity() != column.isIdentity()
				|| !CommonUtils.eq(oldColumn.getFormula(), column.getFormula())
				|| !CommonUtils.eq(oldColumn.getIdentityGenerationType(), column.getIdentityGenerationType())
				|| oldColumn.isIdentity() && !CommonUtils.eq(oldColumn.getSequence(), column.getSequence())) {
			throw new IllegalArgumentException(
					"SAP HANA identity/generated expression changes require explicit DDL: " + column.getName());
		}
		final boolean masked = SapHanaMasks.isMasked(column);
		if (SapHanaMasks.isMasked(oldColumn) && !masked) {
			// Before the type change: only character columns can have a mask
			final SapHanaSqlBuilder drop = createSqlBuilder();
			addAlterTable(table, drop);
			drop.drop().space()._add("MASK (").name(column)._add(")");
			add(result, createOperation(drop.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (!column.clone().setName(oldColumn.getName()).setMaskingFunction(oldColumn.getMaskingFunction())
				.equals(oldColumn))
			addAlterColumnDefinition(table, oldColumn, column, result);
		if (masked && !CommonUtils.eq(oldColumn.getMaskingFunction(), column.getMaskingFunction())
				&& !isMaskModeChanged(originalTable, table))
			addMask(table, oldColumn, column, result);
	}

	private void addAlterColumnDefinition(final Table table, final Column oldColumn, final Column column,
			final List<SqlOperation> result) {
		final SapHanaSqlBuilder builder = createSqlBuilder();
		addAlterTable(table, builder);
		// The shared planner renames the column first.
		builder.alter().space()._add("(").name(column).space().addTypeDefinition(column);
		if (!CommonUtils.eq(oldColumn.getDefaultValue(), column.getDefaultValue())) {
			builder.space().default_().space()
					._add(column.getDefaultValue() == null ? "NULL" : column.getDefaultValue());
		}
		if (oldColumn.isNotNull() != column.isNotNull()) {
			builder.space()._add(column.isNotNull() ? "NOT NULL" : "NULL");
		}
		builder._add(")");
		add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
	}

	@Override
	protected void addRenameColumn(final Table originalTable, final Table table, final Column oldColumn,
			final Column column, final DbObjectDifference diff, final List<SqlOperation> result) {
		final SapHanaSqlBuilder builder = createSqlBuilder();
		builder.rename().column().name(table, getOptions().isDecorateSchemaName())._add(".").name(oldColumn).to()
				.name(column);
		add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
	}
}
