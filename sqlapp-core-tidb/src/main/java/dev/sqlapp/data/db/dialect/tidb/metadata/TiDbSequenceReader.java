/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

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
 * Reads TiDB sequences from {@code information_schema.SEQUENCES} with one
 * query.
 * <p>
 * The catalog has the definition but not the next value, so {@code nextValue}
 * is not read: a sequence recreated from the model starts at its start value.
 * {@code NOCACHE} ({@code CACHE = 0}) is read as a cache size of 0.
 */
public class TiDbSequenceReader extends SequenceReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbSequenceReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Sequence> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Sequence> result = list();
		execute(connection, getSqlNodeCache().getString("sequences.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				result.add(createSequence(rs));
			}
		});
		return result;
	}

	/**
	 * @param rs a row of {@code sequences.sql}
	 * @return the sequence
	 */
	protected Sequence createSequence(final ExResultSet rs) throws SQLException {
		final Sequence sequence = new Sequence(getString(rs, "SEQUENCE_NAME"));
		sequence.setCatalogName(getString(rs, "TABLE_CATALOG"));
		sequence.setSchemaName(getString(rs, "SEQUENCE_SCHEMA"));
		sequence.setStartValue(integer(rs.getBigDecimal("START")));
		sequence.setIncrementBy(integer(rs.getBigDecimal("INCREMENT")));
		sequence.setMinValue(integer(rs.getBigDecimal("MIN_VALUE")));
		sequence.setMaxValue(integer(rs.getBigDecimal("MAX_VALUE")));
		sequence.setCycle(rs.getInt("CYCLE") != 0);
		if (rs.getInt("CACHE") == 0) {
			sequence.setCacheSize(0);
		} else {
			final BigDecimal cache = rs.getBigDecimal("CACHE_VALUE");
			if (cache == null || cache.signum() <= 0) {
				throw new IllegalStateException("Missing or invalid TiDB sequence cache size: " + sequence.getName());
			}
			sequence.setCacheSize(cache.intValueExact());
		}
		final String comment = getString(rs, "COMMENT");
		if (comment != null && !comment.isEmpty()) {
			sequence.setRemarks(comment);
		}
		return sequence;
	}

	private static BigInteger integer(final BigDecimal value) {
		return value == null ? null : value.toBigIntegerExact();
	}
}
