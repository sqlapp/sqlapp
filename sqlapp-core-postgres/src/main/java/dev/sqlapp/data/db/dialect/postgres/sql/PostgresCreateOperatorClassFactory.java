/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.INDEX_METHOD;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.MEMBER_TYPES;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.OPERATOR_FAMILY;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.OPERATOR_FAMILY_SCHEMA;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.SORT_FAMILY;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.STORAGE_TYPE;
import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateOperatorClassFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.FunctionFamily;
import dev.sqlapp.data.schemas.OperatorClass;
import dev.sqlapp.data.schemas.OperatorFamily;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE OPERATOR CLASS
 * 
 * 
 */
public class PostgresCreateOperatorClassFactory extends AbstractCreateOperatorClassFactory<PostgresSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(OperatorClass obj) {
		List<SqlOperation> sqlList = list();
		PostgresSqlBuilder builder = createSqlBuilder();
		addCreateObject(obj, builder);
		addSql(sqlList, builder, SqlType.CREATE, obj);
		return sqlList;
	}

	protected void addCreateObject(final OperatorClass obj, PostgresSqlBuilder builder) {
		addHeader(obj, builder);
		builder.as();
		builder.appendIndent(+1);
		boolean first = true;
		for (String member : members(obj)) {
			first = separator(first, builder);
			builder._add(member);
		}
		String storage = obj.getSpecifics().get(STORAGE_TYPE);
		if (storage != null) {
			separator(first, builder);
			builder._add("STORAGE ")._add(storage);
		} else if (first) {
			// The syntax needs an item; the input type as the storage type changes nothing.
			builder.lineBreak();
			builder._add("STORAGE ");
			PostgresCreateOperatorFactory.addType(obj, builder);
		}
		builder.appendIndent(-1);
	}

	/** Everything before AS. */
	void addHeader(final OperatorClass obj, PostgresSqlBuilder builder) {
		builder.create()._class();
		builder.name(obj, this.getOptions().isDecorateSchemaName());
		if (obj.isDefault()) {
			builder.default_();
		}
		builder.for_().type().space();
		PostgresCreateOperatorFactory.addType(obj, builder);
		builder.using().space()._add(indexMethod(obj));
		if (obj.getSpecifics().get(OPERATOR_FAMILY) != null) {
			builder._add(" FAMILY ");
			addFamilyName(obj, builder);
		}
	}

	/** The family of the class; the server gives it the name of the class by default. */
	void addFamilyName(final OperatorClass obj, PostgresSqlBuilder builder) {
		String family = obj.getSpecifics().get(OPERATOR_FAMILY);
		addSchemaName(obj, obj.getSpecifics().get(OPERATOR_FAMILY_SCHEMA), builder);
		builder._add(getDialect().quote(family == null ? obj.getName() : family));
	}

	List<String> members(final OperatorClass obj) {
		List<String> result = list();
		for (OperatorFamily member : obj.getOperatorFamilies()) {
			result.add(operator(obj, member, member.getSpecifics().get(MEMBER_TYPES)));
		}
		for (FunctionFamily member : obj.getFunctionFamilies()) {
			result.add(function(obj, member, member.getSpecifics().get(MEMBER_TYPES)));
		}
		return result;
	}

	String operator(OperatorClass obj, OperatorFamily member, String types) {
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("OPERATOR ")._add(member.getStrategyNumber())._add(" ");
		addSchemaName(obj, member.getOperatorSchemaName(), builder);
		builder._add(member.getOperator().getName());
		addMemberTypes(types, builder);
		String sortFamily = member.getSpecifics().get(SORT_FAMILY);
		if (sortFamily != null) {
			builder._add(" FOR ORDER BY ")._add(sortFamily);
		}
		return builder.toString();
	}

	String function(OperatorClass obj, FunctionFamily member, String types) {
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("FUNCTION ")._add(member.getSupportNumber());
		addMemberTypes(types, builder);
		builder._add(" ");
		addSchemaName(obj, member.getFunctionSchemaName(), builder);
		String name = member.getFunction().getName();
		builder._add(getDialect().quote(name));
		// the specific name is the name and the argument types
		String specificName = member.getFunction().getSpecificName();
		if (specificName != null && specificName.startsWith(name + "(")) {
			builder._add(specificName.substring(name.length()));
		}
		return builder.toString();
	}

	static String indexMethod(OperatorClass obj) {
		String method = obj.getSpecifics().get(INDEX_METHOD);
		if (method == null && obj.getIndexType() == null) {
			throw new IllegalArgumentException("Operator class " + obj.getName() + " has no index type");
		}
		return method == null ? obj.getIndexType().getSqlValue() : method;
	}

	private static boolean separator(boolean first, PostgresSqlBuilder builder) {
		if (!first) {
			builder._add(",");
		}
		builder.lineBreak();
		return false;
	}

	private static void addMemberTypes(String types, PostgresSqlBuilder builder) {
		if (types != null) {
			builder._add(" (")._add(types)._add(")");
		}
	}

	/** A member without a schema name is in the schema of the class. */
	private void addSchemaName(OperatorClass obj, String schemaName, PostgresSqlBuilder builder) {
		boolean same = CommonUtils.isEmpty(schemaName) || CommonUtils.eq(obj.getSchemaName(), schemaName);
		String name = same ? obj.getSchemaName() : schemaName;
		if (!CommonUtils.isEmpty(name) && (!same || getOptions().isDecorateSchemaName())) {
			builder._add(getDialect().quote(name))._add(".");
		}
	}

}
