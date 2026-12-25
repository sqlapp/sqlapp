/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport;
import dev.sqlapp.data.db.dialect.postgres.PostgresDefaultExpressionSupport;

/**
 * openGauss database with Oracle compatibility ({@code DBCOMPATIBILITY 'A'},
 * the default of {@code CREATE DATABASE}). It differs from {@link OpenGauss}
 * where the mode changes what is stored:
 * <ul>
 * <li>{@code date} in DDL means {@code timestamp(0)}; a date column is written
 * as {@code pg_catalog.date}, which keeps the PostgreSQL date type.</li>
 * <li>The empty string is stored as NULL in character columns, and
 * {@code ||} ignores NULL, as in Oracle. Data transfer and imports already
 * handle this through {@link DefaultExpressionSupport#emptyStringIsNull()}.</li>
 * </ul>
 */
public class OpenGaussA extends OpenGauss {
	private static final long serialVersionUID = 1L;

	/**
	 * Creates the dialect for an openGauss release.
	 *
	 * @param releaseMajor    openGauss major release, 5 or later
	 * @param releaseMinor    openGauss minor release
	 * @param releaseRevision openGauss revision, or null when unknown
	 */
	public OpenGaussA(final int releaseMajor, final int releaseMinor, final Integer releaseRevision) {
		super(releaseMajor, releaseMinor, releaseRevision);
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		// A plain "date" would create timestamp(0) in an A database.
		getDbDataTypes().getDbType(DataType.DATE).setCreateFormat("PG_CATALOG.DATE");
	}

	@Override
	public OpenGaussSqlCompatibility getSqlCompatibility() {
		return OpenGaussSqlCompatibility.A;
	}

	@Override
	public DefaultExpressionSupport getDefaultExpressionSupport() {
		return new OracleModeDefaultExpressionSupport(this);
	}

	private static final class OracleModeDefaultExpressionSupport extends PostgresDefaultExpressionSupport {
		OracleModeDefaultExpressionSupport(final Dialect dialect) {
			super(dialect);
		}

		@Override
		public boolean emptyStringIsNull() {
			return true;
		}

		@Override
		public boolean pipesIgnoreNull() {
			return true;
		}
	}
}
