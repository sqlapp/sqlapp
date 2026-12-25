/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

public class Db2CreateMviewFactory extends Db2CreateTableFactory {
	@Override
	public List<SqlOperation> createSql(Table mview) {
		if (CommonUtils.isEmpty(mview.getDefinition())) {
			throw new IllegalArgumentException(
					"Db2 MQT requires its complete CREATE TABLE definition: " + mview.getName());
		}
		List<SqlOperation> result = new ArrayList<>();
		for (String sql : dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext
				.sql(mview.getSpecifics().get("QUALIFIER"), mview.getSpecifics().get("FUNC_PATH"))) {
			addSql(result, createSqlBuilder()._add(sql), SqlType.SET_SEARCH_PATH_TO_SCHEMA, mview);
		}
		for (String definition : Db2DefinitionSql.statements(mview.getDefinition(), getDialect())) {
			if (definition == null || definition.isBlank() || definition.indexOf('\0') >= 0)
				throw new IllegalArgumentException(
						"Db2 MQT definition requires executable ordered statements: " + mview.getName());
			addSql(result, createSqlBuilder()._add(definition), SqlType.CREATE, mview);
		}
		addIndexDefinitions(mview, result);
		addOtherDefinitions(mview, result);
		return result;
	}
}
