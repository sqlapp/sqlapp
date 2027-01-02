/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

/**
 * BigQuery GoogleSQL DCL {@code REVOKE} on {@code TABLE}, {@code VIEW}, or
 * {@code EXTERNAL TABLE}.
 */
public class BigQueryRevokeObjectPrivilegeFactory extends BigQueryGrantObjectPrivilegeFactory {

	@Override
	protected boolean revoke() {
		return true;
	}
}
