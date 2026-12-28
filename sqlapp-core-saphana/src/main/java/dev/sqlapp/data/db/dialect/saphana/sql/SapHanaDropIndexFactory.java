/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import java.util.List;
import java.util.ArrayList;
import dev.sqlapp.data.db.dialect.saphana.SapHanaCloud;
import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;

/** Platform fulltext indexes have their own DROP statement. */
public class SapHanaDropIndexFactory extends SimpleSqlFactory<Index, SapHanaSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(final Index index) {
		var builder = createSqlBuilder()
				._add(index.getIndexType() == IndexType.FullText && !(getDialect() instanceof SapHanaCloud)
						? "DROP FULLTEXT INDEX"
						: "DROP INDEX")
				.name(index, getOptions().isDecorateSchemaName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.DROP, index);
		return result;
	}
}
