/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

/**
 * BigQuery GoogleSQL DCL {@code REVOKE} on {@code SCHEMA} (dataset).
 */
public class BigQueryRevokeSchemaPrivilegeFactory extends BigQueryGrantSchemaPrivilegeFactory {

	@Override
	protected boolean revoke() {
		return true;
	}
}
