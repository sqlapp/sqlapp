/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

/**
 * Uses SELECT projections when temporal conversion cannot run inside VALUES.
 */
public class DatabricksInsertFactory extends InsertFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		DatabricksDmlSupport.validate(table, getDialect());
		if (table.getColumns().stream().noneMatch(DatabricksJsonHandler::requiresJsonConversion))
			return super.createSql(table);
		// Higher-order expressions cannot be evaluated in Databricks VALUES.
		var result = new java.util.ArrayList<SqlOperation>();
		var builder = createSqlBuilder();
		var signature = createSqlSignature(table);
		var columns = addInsertIntoTable(table, signature, builder);
		builder.lineBreak().select();
		int i = 0;
		for (var column : columns)
			builder.lineBreak().comma(i++ > 0).space()._add(getValueDefinitionForInsert(column, signature));
		addSql(result, builder, getSqlType(), table);
		return result;
	}

	@Override
	protected List<Column> addInsertIntoTable(Table table, SqlSignature signature, AbstractSqlBuilder<?> builder) {
		var columns = super.addInsertIntoTable(table, signature, builder);
		if (table.getColumns().stream().noneMatch(DatabricksJsonHandler::requiresJsonConversion))
			builder.lineBreak().values();
		return columns;
	}

	@Override
	protected void addValues(AbstractSqlBuilder<?> builder) {
		// createSql selects the VALUES or SELECT form.
	}
}
