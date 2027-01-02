/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SimpleBeanUtils;

/**
 * Recreates composite types, preferring the complete definition read from the
 * catalog.
 */
public class PostgresCreateTypeFactory extends AbstractCreateNamedObjectFactory<Type, PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(final Type obj) {
		return createSql(obj, null);
	}

	@Override
	public List<SqlOperation> createSql(final Type obj, final dev.sqlapp.data.db.sql.DdlGenerationScope scope) {
		final List<SqlOperation> warnings = scope != null
				? dev.sqlapp.data.db.sql.NamedTypeDdlValidator.validateAndCollectWarnings(obj, scope)
				: dev.sqlapp.data.db.sql.NamedTypeDdlValidator.validateAndCollectWarnings(obj, getOptions());
		final List<SqlOperation> sqlList = super.createSql(obj);
		if (scope != null && scope.isBatchManaged()) {
			return sqlList;
		}
		return dev.sqlapp.data.db.sql.NamedTypeDdlValidator.appendTrailingWarnings(sqlList, warnings);
	}

	@Override
	protected void addCreateObject(final Type obj, PostgresSqlBuilder builder) {
		if (!CommonUtils.isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
			return;
		}
		builder.create().space()._add("TYPE").space().name(obj, getOptions().isDecorateSchemaName()).as().space()
				._add("(");
		boolean first = true;
		for (var column : obj.getColumns()) {
			builder.comma(!first).name(column).space().typeDefinition(column);
			// Only the collation of the attribute itself: the one it inherits from the schema
			// is the locale of the database, not the name of a collation.
			final String collation = SimpleBeanUtils.getField(column, SchemaProperties.COLLATION.getLabel());
			if (!CommonUtils.isEmpty(column.getCollation()) && !CommonUtils.isEmpty(collation)) {
				builder.space()._add("COLLATE").space();
				appendCollationName(builder, collation);
			}
			first = false;
		}
		builder._add(")");
	}

	private static void appendCollationName(final PostgresSqlBuilder builder, final String collation) {
		final int dot = collation.indexOf('.');
		if (dot > 0 && dot < collation.length() - 1) {
			builder.name(collation.substring(0, dot))._add(".").name(collation.substring(dot + 1));
		} else {
			builder.name(collation);
		}
	}

	@Override
	protected void addOptions(final Type obj, List<SqlOperation> result) {
		if (obj.getRemarks() != null) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.comment().on().space()._add("TYPE").space().name(obj, getOptions().isDecorateSchemaName()).is()
					.sqlChar(obj.getRemarks());
			addSql(result, builder, SqlType.SET_COMMENT, obj);
		}
		obj.getColumns().stream().filter(c -> c.getRemarks() != null).forEach(column -> {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.comment().on().column().space().name(obj, getOptions().isDecorateSchemaName())._add(".")
					.name(column).is().sqlChar(column.getRemarks());
			addSql(result, builder, SqlType.SET_COMMENT, column);
		});
	}
}
