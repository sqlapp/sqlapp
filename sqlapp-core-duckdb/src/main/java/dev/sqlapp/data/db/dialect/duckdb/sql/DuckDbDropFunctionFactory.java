/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import dev.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropFunctionFactory;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.FunctionType;

/**
 * {@code DROP MACRO [TABLE]} for DuckDB.
 */
public class DuckDbDropFunctionFactory extends AbstractDropFunctionFactory<DuckDbSqlBuilder> {

	@Override
	protected void addDropObject(final Function obj, final DuckDbSqlBuilder builder) {
		builder.drop().space()._add("MACRO");
		if (obj.getFunctionType() == FunctionType.Table) {
			builder.space()._add("TABLE");
		}
		builder.space().name(obj, getOptions().isDecorateSchemaName());
	}
}
