/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sybase.Sybase;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * ASE raises an identity counter past keys inserted with {@code identity_insert}
 * by itself. {@code sp_chgattribute ... identity_burn_max} could raise it further,
 * but fails for names that need quotes and while others use the table.
 */
public class SybaseGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Sybase;
	}

	@Override
	public boolean followsInsertedKeys() {
		return true;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return true;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return null;
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) {
		return List.of();
	}
}
