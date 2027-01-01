/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.spanner.util.SpannerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;

/**
 * Starts a new optimizer statistics package. ANALYZE takes no object name, so it
 * belongs to the database and always applies to the connected one.
 */
public class SpannerAnalyzeCatalogFactory extends AbstractSqlFactory<Catalog, SpannerSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Catalog catalog) {
		var builder = createSqlBuilder(getDialect());
		builder._add("ANALYZE");
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.ANALYZE, catalog);
		return result;
	}
}
