/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads OceanBase MySQL-mode sequences from {@code oceanbase.DBA_SEQUENCES}.
 * <p>
 * The catalog has no start value. {@code LAST_NUMBER} is the cache allocation
 * boundary, at or above the next value, and becomes {@code nextValue}, as for
 * Oracle. {@code NOCACHE} is stored as a cache size of 1 and is read as 0.
 * {@code ALTER ... NOMINVALUE} and {@code NOMAXVALUE} store a bound one beyond
 * BIGINT, while {@code CREATE} stores the BIGINT bound itself; both mean no
 * bound and are read as the BIGINT bound.
 * <p>
 * The view requires {@code SELECT} on the {@code oceanbase} database. Without
 * it the sequences are skipped with a warning and the rest of the schema is
 * read, as Oracle does for {@code DBMS_METADATA}.
 */
public class OceanBaseMySqlSequenceReader extends SequenceReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlSequenceReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Sequence> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Sequence> result = list();
		try {
			execute(connection, getSqlNodeCache().getString("sequences.sql"), context, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(final ExResultSet rs) throws SQLException {
					result.add(createSequence(rs));
				}
			});
		} catch (RuntimeException error) {
			if (!OceanBaseMySqlCatalogAccess.isDenied(error))
				throw error;
			logger.warn("OceanBase oceanbase.DBA_SEQUENCES access denied; sequences are skipped,"
					+ " the rest of the schema is read. Grant SELECT on oceanbase.DBA_SEQUENCES to read them.");
			return list();
		}
		return result;
	}

	/**
	 * Creates a sequence from a row of {@code sequences.sql}.
	 *
	 * @param rs a row of {@code sequences.sql}
	 * @return the sequence
	 * @throws SQLException if reading the result set fails
	 */
	protected Sequence createSequence(final ExResultSet rs) throws SQLException {
		final Sequence sequence = new Sequence(getString(rs, "SEQUENCE_NAME"));
		sequence.setCatalogName(getString(rs, "SEQUENCE_CATALOG"));
		sequence.setSchemaName(getString(rs, "SEQUENCE_OWNER"));
		sequence.setMinValue(bound(integer(rs.getBigDecimal("MIN_VALUE"))));
		sequence.setMaxValue(bound(integer(rs.getBigDecimal("MAX_VALUE"))));
		sequence.setIncrementBy(integer(rs.getBigDecimal("INCREMENT_BY")));
		sequence.setNextValue(integer(rs.getBigDecimal("LAST_NUMBER")));
		sequence.setCycle("Y".equalsIgnoreCase(getString(rs, "CYCLE_FLAG")));
		sequence.setOrder("Y".equalsIgnoreCase(getString(rs, "ORDER_FLAG")));
		final BigDecimal cache = rs.getBigDecimal("CACHE_SIZE");
		if (cache == null || cache.signum() <= 0)
			throw new IllegalStateException("Missing or invalid OceanBase sequence cache size: " + sequence.getName());
		if (cache.compareTo(BigDecimal.ONE) == 0) {
			sequence.setCacheSize(0);
		} else {
			try {
				sequence.setCacheSize(cache.intValueExact());
			} catch (final ArithmeticException e) {
				throw new IllegalStateException(
						"OceanBase sequence cache size exceeds Integer.MAX_VALUE for " + sequence.getName() + ": "
								+ cache,
						e);
			}
		}
		return sequence;
	}

	private static final BigInteger BIGINT_MIN = BigInteger.valueOf(Long.MIN_VALUE);
	private static final BigInteger BIGINT_MAX = BigInteger.valueOf(Long.MAX_VALUE);

	private static BigInteger bound(final BigInteger value) {
		if (value == null)
			return null;
		return value.max(BIGINT_MIN).min(BIGINT_MAX);
	}

	private static BigInteger integer(final BigDecimal value) {
		return value == null ? null : value.toBigIntegerExact();
	}
}
