/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

public class Db2CreateMaterializedViewFactory extends Db2CreateTableFactory {
	@Override
	public List<SqlOperation> createSql(Table materializedView) {
		if (CommonUtils.isEmpty(materializedView.getDefinition())) {
			throw new IllegalArgumentException(
					"Db2 MQT requires its complete CREATE TABLE definition: " + materializedView.getName());
		}
		List<SqlOperation> result = new ArrayList<>();
		for (String sql : dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext
				.sql(materializedView.getSpecifics().get("QUALIFIER"), materializedView.getSpecifics().get("FUNC_PATH"))) {
			addSql(result, createSqlBuilder()._add(sql), SqlType.SET_SEARCH_PATH_TO_SCHEMA, materializedView);
		}
		for (String definition : Db2DefinitionSql.statements(materializedView.getDefinition(), getDialect())) {
			if (definition == null || definition.isBlank() || definition.indexOf('\0') >= 0)
				throw new IllegalArgumentException(
						"Db2 MQT definition requires executable ordered statements: " + materializedView.getName());
			addSql(result, createSqlBuilder()._add(definition), SqlType.CREATE, materializedView);
		}
		addIndexDefinitions(materializedView, result);
		addOtherDefinitions(materializedView, result);
		return result;
	}
}
