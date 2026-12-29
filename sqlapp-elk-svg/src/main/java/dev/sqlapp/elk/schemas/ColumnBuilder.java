/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-graphviz.
 *
 * sqlapp-graphviz is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-graphviz is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-graphviz.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.elk.schemas;

import java.util.function.BiFunction;
import java.util.function.Function;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TypeStructure;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ColumnBuilder {

	private ColumnBuilder() {
	}

	public static ColumnBuilder create() {
		ColumnBuilder builder = new ColumnBuilder();
		return builder;
	}

	public static ColumnBuilder createSimple() {
		ColumnBuilder builder = new ColumnBuilder();
		builder.setDataType((c, type) -> null);
		builder.setNotNull(c -> null);
		builder.setIdentity(c -> null);
		builder.setDefaultValue(c -> null);
		builder.setCheck(c -> null);
		return builder;
	}

	private Function<Column, String> notNull = (c) -> {
		return c.isNotNull() ? "(NN)" : "";
	};

	private Function<Column, String> identity = (c) -> {
		return c.isIdentity() ? "IDENTITY" : "";
	};

	private Function<Column, String> defaultValue = (c) -> {
		return c.getDefaultValue();
	};

	private Function<Column, String> check = (c) -> {
		return c.getCheck();
	};

	private BiFunction<Column, String, String> dataType = (c, type) -> {
		return type;
	};

	public String build(Column column) {
		StringBuilder builder = new StringBuilder();
		createDataType(builder, column);
		createNotNull(builder, column);
		createIdentity(builder, column);
		createDefaultValue(builder, column);
		createCheck(builder, column);
		return builder.toString();
	}

	private void append(StringBuilder builder, String value) {
		if (CommonUtils.isEmpty(value)) {
			return;
		}
		if (builder.length() > 0) {
			builder.append(" ");
		}
		builder.append(value);
	}

	private void createNotNull(StringBuilder builder, Column column) {
		String value = notNull.apply(column);
		append(builder, value);
	}

	private void createDataType(StringBuilder builder, final Column column) {
		String type = namedTypeText(column);
		if (type == null) {
			Dialect dialect = column.getDialect();
			if (dialect == null) {
				dialect = DialectResolver.getInstance().getDefaultDialect();
			}
			AbstractSqlBuilder<?> sqlBuilder = dialect.createSqlBuilder();
			try {
				sqlBuilder.addTypeDefinition(column);
				type = sqlBuilder.toString();
			} catch (UnsupportedOperationException e) {
				type = column.getDataTypeName() != null ? column.getDataTypeName()
						: column.getTypeStructure() != null ? column.getTypeStructure().toString() : "";
			}
		}
		String value = dataType.apply(column, type);
		append(builder, value);
	}

	private static String namedTypeText(final Column column) {
		final String base;
		final TypeStructure structure = column.getTypeStructure();
		if (structure != null && structure.kind() == TypeStructure.Kind.TYPE) {
			final TypeStructure.NamedTypeName ref = structure.namedType();
			base = qualifyIfOtherSchema(column, ref.schemaName(), ref.name());
		} else if (!CommonUtils.isEmpty(column.getDomainName())) {
			final String domain = qualifyIfOtherSchema(column, column.getDomainSchemaName(), column.getDomainName());
			base = CommonUtils.isEmpty(column.getDomainColumnName()) ? domain
					: domain + "." + column.getDomainColumnName();
		} else {
			return null;
		}
		return base + (base.contains("[") ? "" : "[]".repeat(Math.max(0, column.getArrayDimension())));
	}

	private static String qualifyIfOtherSchema(final Column column, final String targetSchema, final String name) {
		if (CommonUtils.isEmpty(targetSchema)) {
			return name;
		}
		final Table table = column.getTable();
		final Schema owner = table == null ? null : table.getAncestor(Schema.class);
		final String ownerSchema = owner != null ? owner.getName()
				: table != null ? table.getSchemaName() : column.getSchemaName();
		if (targetSchema.equals(ownerSchema)) {
			return name;
		}
		return targetSchema + "." + name;
	}

	private void createIdentity(StringBuilder builder, Column column) {
		String value = identity.apply(column);
		append(builder, value);
	}

	private void createDefaultValue(StringBuilder builder, Column column) {
		String value = defaultValue.apply(column);
		append(builder, value);
	}

	private void createCheck(StringBuilder builder, Column column) {
		String value = check.apply(column);
		append(builder, value);
	}
}
