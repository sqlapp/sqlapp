/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateDomainFactory;
import dev.sqlapp.data.schemas.Domain;

/**
 * Recreates PostgreSQL domains and enum types represented by Schema domains.
 */
public class PostgresCreateDomainFactory extends AbstractCreateDomainFactory<PostgresSqlBuilder> {
	@Override
	protected boolean supportsDomainChecks() {
		return true;
	}

	@Override
	protected boolean supportsUnvalidatedDomainChecks() {
		return getDialect() instanceof dev.sqlapp.data.db.dialect.postgres.Postgres92;
	}

	@Override
	protected void addCreateObject(final Domain obj, final PostgresSqlBuilder builder) {
		if (obj.getDataType() == DataType.ENUM && !obj.getChecks().isEmpty()) {
			throw new IllegalArgumentException("PostgreSQL enum types cannot have domain checks: " + obj.getName());
		}
		if (!isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
			return;
		}
		builder.create().space()._add(obj.getDataType() == DataType.ENUM ? "TYPE" : "DOMAIN");
		builder.name(obj, getOptions().isDecorateSchemaName()).as().space();
		if (obj.getDataType() == DataType.ENUM) {
			builder._add("ENUM (");
			boolean first = true;
			for (String value : obj.getValues()) {
				if (!first)
					builder._add(", ");
				builder._add("'" + value.replace("'", "''") + "'");
				first = false;
			}
			builder._add(")");
		} else {
			if (obj.getDataType() == DataType.OTHER && !isEmpty(obj.getDataTypeName())) {
				// Catalog format_type preserves qualified, quoted user-defined type names.
				builder._add(obj.getDataTypeName());
			} else {
				builder.typeDefinition(obj.getDataType(), obj.getDataTypeName(), obj.getLength(), obj.getScale());
			}
			if (obj.getArrayDimension() > 0)
				builder._add("[]".repeat(obj.getArrayDimension()));
			if (!isEmpty(obj.getDefaultValue()))
				builder.space()._add("DEFAULT ")._add(obj.getDefaultValue());
			if (obj.isNotNull())
				builder.space()._add("NOT NULL");
			if (!isEmpty(obj.getCheck()))
				builder.space()._add("CHECK (")._add(obj.getCheck())._add(")");
			for (var check : obj.getChecks()) {
				if (Boolean.FALSE.equals(check.getEnforced()) || check.getDeferrability() != null
						&& check.getDeferrability() != dev.sqlapp.data.schemas.Deferrability.NotDeferrable) {
					throw new IllegalArgumentException(
							"PostgreSQL domain checks must be enabled and not deferrable: " + check.getName());
				}
				if (Boolean.FALSE.equals(check.getValidated())) {
					if (!(getDialect() instanceof dev.sqlapp.data.db.dialect.postgres.Postgres92))
						throw new UnsupportedOperationException("Unvalidated domain checks require PostgreSQL 9.2 or later");
					continue; // CREATE DOMAIN has no NOT VALID clause; add it below via ALTER DOMAIN.
				}
				if (!isEmpty(check.getName()))
					builder.space()._add("CONSTRAINT").space().name(check.getName());
				builder.space()._add("CHECK (")._add(check.getExpression())._add(")");
			}
		}
	}

	@Override
	protected void addOptions(final Domain obj, List<SqlOperation> sqlList) {
		for (var check : obj.getChecks()) {
			if (!Boolean.FALSE.equals(check.getValidated())) continue;
			var builder = createSqlBuilder();
			builder.alter().space()._add("DOMAIN").space().name(obj, getOptions().isDecorateSchemaName())
					.space()._add("ADD CONSTRAINT ").name(check, false).space()._add("CHECK (")
					._add(check.getExpression())._add(") NOT VALID");
			addSql(sqlList, builder, SqlType.ALTER, obj);
		}
		if (obj.getRemarks() == null)
			return;
		PostgresSqlBuilder builder = createSqlBuilder();
		builder.comment().on().space()._add(obj.getDataType() == DataType.ENUM ? "TYPE" : "DOMAIN");
		builder.space().name(obj, getOptions().isDecorateSchemaName()).is().sqlChar(obj.getRemarks());
		addSql(sqlList, builder, SqlType.SET_COMMENT, obj);
	}

}
