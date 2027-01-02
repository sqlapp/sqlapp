/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery GoogleSQL DCL {@code GRANT} on {@code TABLE}, {@code VIEW}, or
 * {@code EXTERNAL TABLE}.
 */
public class BigQueryGrantObjectPrivilegeFactory extends SimpleSqlFactory<ObjectPrivilege, BigQuerySqlBuilder> {

	public static final String OBJECT_TYPE = "OBJECT_TYPE";
	private static final Set<String> SUPPORTED_KINDS = Set.of("TABLE", "VIEW", "EXTERNAL TABLE");

	protected boolean revoke() {
		return false;
	}

	@Override
	public List<SqlOperation> createSql(final ObjectPrivilege object) {
		final String rawKind = Objects.toString(object.getSpecifics().get(OBJECT_TYPE), "TABLE").trim()
				.toUpperCase(Locale.ROOT);
		if (!SUPPORTED_KINDS.contains(rawKind)) {
			throw new IllegalArgumentException(
					"BigQuery object DCL requires OBJECT_TYPE of TABLE, VIEW, or EXTERNAL TABLE: " + rawKind);
		}
		final String role = object.getPrivilege();
		final String grantee = object.getGranteeName();
		if (CommonUtils.isEmpty(role) || CommonUtils.isEmpty(grantee) || CommonUtils.isEmpty(object.getObjectName())) {
			throw new IllegalArgumentException(
					"BigQuery object DCL requires role (privilege), principal (granteeName), and objectName");
		}
		final Table target = new Table(object.getObjectName()).setSchemaName(object.getSchemaName());
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder._add(revoke() ? "REVOKE " : "GRANT ")
				._add(getDialect().quote(role))
				._add(" ON ")._add(rawKind).space()
				.name(target, getOptions().isDecorateSchemaName())
				._add(revoke() ? " FROM " : " TO ")
				.sqlChar(grantee);
		return List.of(createOperation(builder.toString(), revoke() ? SqlType.REVOKE : SqlType.GRANT, object));
	}
}
