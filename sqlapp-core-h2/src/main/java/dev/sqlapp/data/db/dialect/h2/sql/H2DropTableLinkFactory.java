/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableLink;

/** DROP TABLE of a linked table; the table of the other database stays. */
public class H2DropTableLinkFactory extends SimpleSqlFactory<TableLink, H2SqlBuilder> {
	@Override
	public List<SqlOperation> createSql(TableLink link) {
		var builder = createSqlBuilder(getDialect());
		builder._add("DROP TABLE ").name(link, getOptions().isDecorateSchemaName());
		var result = new ArrayList<SqlOperation>();
		addSql(result, builder, SqlType.DROP, link);
		return result;
	}
}
