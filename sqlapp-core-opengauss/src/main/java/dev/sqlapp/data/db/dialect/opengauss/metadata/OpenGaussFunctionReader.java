/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres84FunctionReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeLookup;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads openGauss functions and procedures. A procedure ({@code prokind='p'})
 * has an Oracle-style body that the shared model cannot split, so it keeps the
 * catalog CREATE DDL as its definition, marked {@code ROUTINE_KIND=PROCEDURE}
 * as on PostgreSQL 11 and later. The {@code /} line that openGauss appends to
 * procedure DDL is removed. Routines that belong to a package are not read.
 */
public class OpenGaussFunctionReader extends Postgres84FunctionReader {
	public OpenGaussFunctionReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Function createFunction(final ExResultSet rs, final PostgresTypeLookup types) throws SQLException {
		final Function function = super.createFunction(rs, types);
		if ("p".equals(getString(rs, "prokind"))) {
			function.setDefinition(withoutTerminator(getString(rs, "functiondef")));
			function.getSpecifics().put("ROUTINE_KIND", "PROCEDURE");
		}
		return function;
	}

	/**
	 * Removes a trailing {@code /} line, which only terminates the statement in
	 * gsql.
	 *
	 * @param ddl the catalog DDL
	 * @return the DDL without the terminator
	 */
	static String withoutTerminator(final String ddl) {
		if (ddl == null) {
			return null;
		}
		final String text = ddl.stripTrailing();
		if (text.endsWith("\n/")) {
			return text.substring(0, text.length() - 2).stripTrailing();
		}
		return text;
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("functions.sql");
	}
}
