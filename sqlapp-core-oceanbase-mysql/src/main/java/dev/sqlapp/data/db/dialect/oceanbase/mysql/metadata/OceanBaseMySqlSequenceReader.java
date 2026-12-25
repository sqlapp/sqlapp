/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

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
 * boundary, at or above the next value, and becomes {@code lastValue}, as for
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
	/** ER_TABLEACCESS_DENIED_ERROR and ER_DBACCESS_DENIED_ERROR. */
	private static final Set<Integer> DENIED = Set.of(1142, 1044);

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
			if (!isDenied(error, Collections.newSetFromMap(new IdentityHashMap<>())))
				throw error;
			logger.warn("OceanBase oceanbase.DBA_SEQUENCES access denied; sequences are skipped,"
					+ " the rest of the schema is read. Grant SELECT on oceanbase.DBA_SEQUENCES to read them.");
			return list();
		}
		return result;
	}

	/**
	 * @param rs a row of {@code sequences.sql}
	 * @return the sequence
	 */
	protected Sequence createSequence(final ExResultSet rs) throws SQLException {
		final Sequence sequence = new Sequence(getString(rs, "SEQUENCE_NAME"));
		sequence.setCatalogName(getString(rs, "SEQUENCE_CATALOG"));
		sequence.setSchemaName(getString(rs, "SEQUENCE_OWNER"));
		sequence.setMinValue(bound(integer(rs.getBigDecimal("MIN_VALUE"))));
		sequence.setMaxValue(bound(integer(rs.getBigDecimal("MAX_VALUE"))));
		sequence.setIncrementBy(integer(rs.getBigDecimal("INCREMENT_BY")));
		sequence.setLastValue(integer(rs.getBigDecimal("LAST_NUMBER")));
		sequence.setCycle("Y".equalsIgnoreCase(getString(rs, "CYCLE_FLAG")));
		sequence.setOrder("Y".equalsIgnoreCase(getString(rs, "ORDER_FLAG")));
		final BigDecimal cache = rs.getBigDecimal("CACHE_SIZE");
		if (cache == null || cache.signum() <= 0)
			throw new IllegalStateException("Missing or invalid OceanBase sequence cache size: " + sequence.getName());
		sequence.setCacheSize(cache.compareTo(BigDecimal.ONE) == 0 ? 0 : cache.intValueExact());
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

	private static boolean isDenied(final Throwable error, final Set<Throwable> seen) {
		if (error == null || !seen.add(error))
			return false;
		if (error instanceof SQLException sql) {
			if (DENIED.contains(sql.getErrorCode()))
				return true;
			if (isDenied(sql.getNextException(), seen))
				return true;
		}
		return isDenied(error.getCause(), seen);
	}
}
