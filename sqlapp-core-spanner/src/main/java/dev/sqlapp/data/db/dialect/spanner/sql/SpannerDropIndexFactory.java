/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import dev.sqlapp.data.db.dialect.spanner.util.SpannerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;

/** GoogleSQL DROP for regular, vector and search indexes. */
public class SpannerDropIndexFactory extends AbstractDropNamedObjectFactory<Index, SpannerSqlBuilder> {
	@Override
	protected void addDropObject(final Index index, final SpannerSqlBuilder builder) {
		SpannerIndexValidation.requireStandaloneIndex(index);
		builder.drop();
		if (index.getIndexType() == IndexType.FullText) {
			builder.space()._add("SEARCH");
		}
		// GoogleSQL permits DROP INDEX for vector indexes too.
		builder.index().ifExists(getOptions().isDropIfExists()).name(index, getOptions().isDecorateSchemaName());
	}
}
