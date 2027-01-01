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

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateOperatorFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.properties.DataTypeProperties;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE OPERATOR
 * 
 * 
 */
public class PostgresCreateOperatorFactory extends AbstractCreateOperatorFactory<PostgresSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(Operator obj) {
		List<SqlOperation> sqlList = list();
		PostgresSqlBuilder builder = createSqlBuilder();
		addCreateObject(obj, builder);
		addSql(sqlList, builder, SqlType.CREATE, obj);
		return sqlList;
	}

	/**
	 * PostgreSQL has no {@code CREATE OR REPLACE OPERATOR}. The function, the
	 * commutator and the negator are in the schema of the operator unless they name
	 * another one; an estimator without a schema name is found by the search path.
	 */
	protected void addCreateObject(final Operator obj, PostgresSqlBuilder builder) {
		builder.create().operator().space();
		addQualifiedName(obj, null, obj.getName(), builder);
		builder.space()._add("(");
		builder.appendIndent(1);
		boolean first = true;
		if (obj.getFunctionName() != null) {
			first = separator(first, builder);
			builder.procedure().eq();
			addQualifiedFunctionName(obj, obj.getFunctionSchemaName(), obj.getFunctionName(), builder);
		}
		if (obj.getLeftArgument() != null) {
			first = separator(first, builder);
			builder.leftarg().eq();
			addType(obj.getLeftArgument(), builder);
		}
		if (obj.getRightArgument() != null) {
			first = separator(first, builder);
			builder.rightarg().eq();
			addType(obj.getRightArgument(), builder);
		}
		if (obj.getCommutativeOperatorName() != null) {
			first = separator(first, builder);
			builder.commutator().eq();
			addOperatorReference(obj, obj.getCommutativeOperatorSchemaName(), obj.getCommutativeOperatorName(), builder);
		}
		if (obj.getNegationOperatorName() != null) {
			first = separator(first, builder);
			builder.negator().eq();
			addOperatorReference(obj, obj.getNegationOperatorSchemaName(), obj.getNegationOperatorName(), builder);
		}
		if (obj.getRestrictFunctionName() != null) {
			first = separator(first, builder);
			builder.restrict().eq();
			addEstimator(obj.getRestrictFunctionSchemaName(), obj.getRestrictFunctionName(), builder);
		}
		if (obj.getJoinFunctionName() != null) {
			first = separator(first, builder);
			builder.join().eq();
			addEstimator(obj.getJoinFunctionSchemaName(), obj.getJoinFunctionName(), builder);
		}
		if (obj.isHashes()) {
			first = separator(first, builder);
			builder.hashes();
		}
		if (obj.isMerges()) {
			first = separator(first, builder);
			builder.merges();
		}
		builder.appendIndent(-1);
		builder.lineBreak();
		builder._add(")");
	}

	private static boolean separator(boolean first, PostgresSqlBuilder builder) {
		if (!first) {
			builder._add(",");
		}
		builder.lineBreak();
		return false;
	}

	/** A type that the dialect knows has no name of its own, only a data type. */
	static void addType(DataTypeProperties<?> argument, PostgresSqlBuilder builder) {
		if (CommonUtils.isEmpty(argument.getDataTypeName())) {
			builder.typeDefinition(argument);
		} else {
			builder._add(argument.getDataTypeName());
		}
	}

	/** An operator name is never quoted. */
	private void addQualifiedName(Operator obj, String schemaName, String name, PostgresSqlBuilder builder) {
		addSchemaName(obj, schemaName, builder);
		builder._add(name);
	}

	private void addOperatorReference(Operator obj, String schemaName, String name, PostgresSqlBuilder builder) {
		if (isQualified(obj, schemaName)) {
			builder._add("OPERATOR(");
			addQualifiedName(obj, schemaName, name, builder);
			builder._add(")");
		} else {
			builder._add(name);
		}
	}

	private void addQualifiedFunctionName(Operator obj, String schemaName, String name, PostgresSqlBuilder builder) {
		addSchemaName(obj, schemaName, builder);
		builder._add(getDialect().quote(name));
	}

	private void addEstimator(String schemaName, String name, PostgresSqlBuilder builder) {
		if (!CommonUtils.isEmpty(schemaName)) {
			builder._add(getDialect().quote(schemaName))._add(".");
		}
		builder._add(getDialect().quote(name));
	}

	private void addSchemaName(Operator obj, String schemaName, PostgresSqlBuilder builder) {
		if (isQualified(obj, schemaName)) {
			String name = CommonUtils.isEmpty(schemaName) ? obj.getSchemaName() : schemaName;
			builder._add(getDialect().quote(name))._add(".");
		}
	}

	private boolean isQualified(Operator obj, String schemaName) {
		if (CommonUtils.isEmpty(schemaName) || CommonUtils.eq(obj.getSchemaName(), schemaName)) {
			return getOptions().isDecorateSchemaName() && !CommonUtils.isEmpty(obj.getSchemaName());
		}
		return true;
	}

}
