/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.util.List;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83DomainReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads openGauss domains and enum types with a query that dolphin can also
 * run (see {@code domains.sql}). In a {@code B} database the types dolphin
 * creates for {@code ENUM} columns are not read: they belong to their column,
 * which is read as {@code ENUM(...)}.
 */
public class OpenGaussDomainReader extends Postgres83DomainReader {
	/** The name dolphin gives the type of an ENUM column. */
	static final Pattern ANONYMOUS_ENUM = Pattern.compile(".+_anonymous_enum_\\d+");

	public OpenGaussDomainReader(final Dialect dialect) {
		super(dialect);
	}

	/** Not the query PostgreSQL 9.2 and later use: dolphin reads its {@code #} as a comment. */
	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("domains.sql");
	}

	@Override
	protected List<Domain> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Domain> result = super.doGetAll(connection, context, productVersionInfo);
		if (getDialect() instanceof OpenGaussB) {
			result.removeIf(domain -> ANONYMOUS_ENUM.matcher(domain.getName()).matches());
		}
		return result;
	}
}
