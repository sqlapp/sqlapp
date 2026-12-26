/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.Postgres90;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresUtils;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE TABLESPACE and its comment. The directory must exist on the target
 * server. The statement cannot run in a transaction block.
 */
public class PostgresCreateTableSpaceFactory extends SimpleSqlFactory<TableSpace, PostgresSqlBuilder> {

	/** Specifics key of {@code pg_tablespace.spcoptions}. */
	public static final String OPTIONS_KEY = "spcoptions";

	@Override
	public List<SqlOperation> createSql(final TableSpace tableSpace) {
		final String name = PostgresSecuritySql.require(tableSpace.getName(), "CREATE TABLESPACE requires a name");
		PostgresSecuritySql.checkNotReserved(getDialect(), "tablespace", name);
		final String location = PostgresSecuritySql.require(tableSpace.getLocation(),
				"CREATE TABLESPACE requires location, a directory on the server: " + name);
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("CREATE TABLESPACE ")._add(PostgresSecuritySql.quote(name));
		if (!CommonUtils.isEmpty(tableSpace.getOwnerName())) {
			builder._add(" OWNER ")._add(PostgresSecuritySql.quote(tableSpace.getOwnerName()));
		}
		builder._add(" LOCATION ")._add(getDialect().toStringLiteral(location));
		final List<String> options = new ArrayList<>();
		PostgresUtils.parseRelOption(tableSpace.getSpecifics().get(OPTIONS_KEY)).forEach((key, value) -> options
				.add(PostgresSecuritySql.quote(key) + " = " + getDialect().toStringLiteral(value)));
		if (!options.isEmpty()) {
			if (!(getDialect() instanceof Postgres90)) {
				throw new IllegalArgumentException("Tablespace options require PostgreSQL 9.0 or later: " + name);
			}
			builder._add(" WITH (")._add(String.join(", ", options))._add(")");
		}
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations, builder, SqlType.CREATE, tableSpace);
		if (!CommonUtils.isEmpty(tableSpace.getRemarks())) {
			addSql(operations,
					createSqlBuilder()._add("COMMENT ON TABLESPACE ")._add(PostgresSecuritySql.quote(name))._add(" IS ")
							._add(getDialect().toStringLiteral(tableSpace.getRemarks())),
					SqlType.SET_COMMENT, tableSpace);
		}
		return operations;
	}
}
