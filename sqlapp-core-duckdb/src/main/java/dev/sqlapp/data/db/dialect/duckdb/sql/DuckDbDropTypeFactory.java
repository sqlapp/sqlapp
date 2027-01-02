/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import dev.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropTypeFactory;

/** {@code DROP TYPE} for DuckDB types other than ENUM. */
public class DuckDbDropTypeFactory extends AbstractDropTypeFactory<DuckDbSqlBuilder> {
}
