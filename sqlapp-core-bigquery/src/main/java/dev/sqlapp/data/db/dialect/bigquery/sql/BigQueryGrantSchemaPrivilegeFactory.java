/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaPrivilege;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery GoogleSQL DCL {@code GRANT} on {@code SCHEMA} (dataset).
 */
public class BigQueryGrantSchemaPrivilegeFactory extends SimpleSqlFactory<SchemaPrivilege, BigQuerySqlBuilder> {

	protected boolean revoke() {
		return false;
	}

	@Override
	public List<SqlOperation> createSql(final SchemaPrivilege object) {
		final String role = object.getPrivilege();
		final String grantee = object.getGranteeName();
		final String schemaName = object.getSchemaName();
		if (CommonUtils.isEmpty(role) || CommonUtils.isEmpty(grantee) || CommonUtils.isEmpty(schemaName)) {
			throw new IllegalArgumentException(
					"BigQuery schema DCL requires role (privilege), principal (granteeName), and schemaName");
		}
		final Schema target = new Schema(schemaName);
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder._add(revoke() ? "REVOKE " : "GRANT ")
				._add(getDialect().quote(role))
				._add(" ON SCHEMA ")
				.name(target)
				._add(revoke() ? " FROM " : " TO ")
				.sqlChar(grantee);
		return List.of(createOperation(builder.toString(), revoke() ? SqlType.REVOKE : SqlType.GRANT, object));
	}
}
