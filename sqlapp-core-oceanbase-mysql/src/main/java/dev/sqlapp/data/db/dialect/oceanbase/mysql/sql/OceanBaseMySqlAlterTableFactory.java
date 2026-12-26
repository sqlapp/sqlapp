/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import static dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlAlterTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.Table;

/**
 * MySQL ALTER TABLE plus the OceanBase storage options of
 * {@link OceanBaseMySqlTableOptions}.
 * <p>
 * A removed option is set back to the OceanBase built-in default. A changed
 * column group drops the old groups and adds the new ones in separate
 * statements, because OceanBase does not combine them with other clauses; each
 * statement rewrites the table data. The organization cannot be changed in
 * place, and the change fails.
 */
public class OceanBaseMySqlAlterTableFactory extends MySqlAlterTableFactory {
	/** Creates the factory. */
	public OceanBaseMySqlAlterTableFactory() {
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final Table original = difference.getOriginal(Table.class);
		final Table target = difference.getTarget(Table.class);
		if (!(getDialect() instanceof OceanBaseMySql43)) {
			requireRelease43(original);
			requireRelease43(target);
		}
		if (original != null && target != null) {
			final String orgBefore = Objects.requireNonNullElse(organization(value(original, ORGANIZATION)),
					DEFAULT_ORGANIZATION);
			final String orgAfter = Objects.requireNonNullElse(organization(value(target, ORGANIZATION)),
					DEFAULT_ORGANIZATION);
			if (!orgBefore.equals(orgAfter))
				throw new UnsupportedOperationException(
						"Changing the OceanBase table organization requires recreating the table: " + target.getName());
		}
		final List<SqlOperation> result = super.createDiffSql(difference);
		final String before = columnGroup(value(original, COLUMN_GROUP));
		final String after = columnGroup(value(target, COLUMN_GROUP));
		if (target != null && !Objects.equals(before, after)) {
			if (before != null)
				add(result, columnGroupOperation(original, target, "DROP", before));
			if (after != null)
				add(result, columnGroupOperation(original, target, "ADD", after));
		}
		return result;
	}

	private SqlOperation columnGroupOperation(final Table original, final Table target, final String action,
			final String columnGroup) {
		final MySqlSqlBuilder builder = createSqlBuilder();
		addAlterTable(target, builder);
		builder.space()._add(action + " COLUMN GROUP(" + columnGroup + ")");
		return createOperation(builder.toString(), SqlType.ALTER, original, target);
	}

	@Override
	protected void addTableOptions(final Map<String, Difference<?>> allDiff, final MySqlSqlBuilder builder) {
		super.addTableOptions(allDiff, builder);
		if (allDiff.containsKey(COMPRESSION)) {
			final String before = Objects.requireNonNullElse(compression(original(allDiff, COMPRESSION)),
					DEFAULT_COMPRESSION);
			final String after = Objects.requireNonNullElse(compression(target(allDiff, COMPRESSION)),
					DEFAULT_COMPRESSION);
			if (!before.equals(after))
				option(builder, "COMPRESSION", literal(after));
		}
		if (allDiff.containsKey(BLOCK_SIZE)) {
			final int before = Objects.requireNonNullElse(blockSize(original(allDiff, BLOCK_SIZE)),
					DEFAULT_BLOCK_SIZE);
			final int after = Objects.requireNonNullElse(blockSize(target(allDiff, BLOCK_SIZE)), DEFAULT_BLOCK_SIZE);
			if (before != after)
				option(builder, "BLOCK_SIZE", String.valueOf(after));
		}
		if (allDiff.containsKey(TABLEGROUP)) {
			final String before = Objects.requireNonNullElse(original(allDiff, TABLEGROUP), "");
			final String after = Objects.requireNonNullElse(target(allDiff, TABLEGROUP), "");
			if (!before.equals(after))
				option(builder, "TABLEGROUP", after.isEmpty() ? "''" : getDialect().quote(after));
		}
		if (allDiff.containsKey(TABLE_MODE)) {
			final String before = Objects.requireNonNullElse(tableMode(original(allDiff, TABLE_MODE)),
					DEFAULT_TABLE_MODE);
			final String after = Objects.requireNonNullElse(tableMode(target(allDiff, TABLE_MODE)), DEFAULT_TABLE_MODE);
			if (!before.equals(after))
				option(builder, "TABLE_MODE", literal(after));
		}
		if (allDiff.containsKey(DUPLICATE_SCOPE)) {
			final String before = Objects.requireNonNullElse(duplicateScope(original(allDiff, DUPLICATE_SCOPE)),
					DEFAULT_DUPLICATE_SCOPE);
			final String after = Objects.requireNonNullElse(duplicateScope(target(allDiff, DUPLICATE_SCOPE)),
					DEFAULT_DUPLICATE_SCOPE);
			if (!before.equals(after))
				option(builder, "DUPLICATE_SCOPE", literal(after));
		}
	}

	private static String original(final Map<String, Difference<?>> allDiff, final String key) {
		return allDiff.get(key).getOriginal(String.class);
	}

	private static String target(final Map<String, Difference<?>> allDiff, final String key) {
		return allDiff.get(key).getTarget(String.class);
	}

	private static void option(final MySqlSqlBuilder builder, final String name, final String value) {
		if (builder.isFirstElement())
			builder.space();
		else
			builder.comma(true);
		builder._add(name + " = " + value);
		builder.setFirstElement(false);
	}
}
