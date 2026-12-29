/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.Connection;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.NamedArgument;

/**
 * A lazy, invocation-local snapshot of the type catalog for routine metadata.
 * Cross-schema argument and return types must be available even in a filtered
 * routine export. Nothing is cached across reads or connections, and callers
 * receive independent argument objects.
 */
public final class PostgresTypeLookup {
	private final Connection connection;
	private final Dialect dialect;
	private Map<Long, NamedArgument> types;

	public PostgresTypeLookup(Connection connection, Dialect dialect) {
		this.connection = connection;
		this.dialect = dialect;
	}

	public NamedArgument get(String typeId) {
		long oid = PostgresUtils.typeOid(typeId);
		if (types == null)
			types = PostgresUtils.readTypeInfo(connection, dialect, null);
		return PostgresUtils.requireType(types, oid).clone();
	}

	public List<NamedArgument> get(String[] typeIds) {
		return Arrays.stream(typeIds).map(this::get).toList();
	}
}
