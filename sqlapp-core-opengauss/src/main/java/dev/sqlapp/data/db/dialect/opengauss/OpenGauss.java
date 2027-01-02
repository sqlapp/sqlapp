/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.util.Map;

import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussCatalogReader;
import dev.sqlapp.data.db.dialect.opengauss.sql.OpenGaussSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.postgres.Postgres92;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.ProductVersionInfo;

/**
 * openGauss 5.0 and later, for a database with PostgreSQL compatibility
 * ({@code DBCOMPATIBILITY 'PG'}), or with Teradata compatibility ({@code C}),
 * which keeps the same semantics for what sqlapp reads and generates. The server kernel derives from PostgreSQL
 * 9.2.4, which it reports as its version, so this dialect inherits the 9.2
 * behavior and overrides only what openGauss does differently. Oracle
 * compatible databases use {@link OpenGaussA}, and MySQL compatible databases
 * with the {@code dolphin} extension use {@link OpenGaussB}.
 * <p>
 * The dialect carries the openGauss release. A Schema model read through it
 * records that release under the product name {@code openGauss}, together with
 * the {@value OpenGaussSqlCompatibility#OPTION_NAME} option, so Schema XML
 * resolves back to the same dialect without a connection.
 */
public class OpenGauss extends Postgres92 {
	private static final long serialVersionUID = 1L;

	private final int releaseMajor;
	private final int releaseMinor;
	private final Integer releaseRevision;
	private final OpenGaussSqlCompatibility sqlCompatibility;

	/**
	 * Creates the dialect for an openGauss release. Prefer
	 * {@code DialectResolver.getInstance().getDialect("openGauss", major, minor, revision)}.
	 *
	 * @param releaseMajor    openGauss major release, 5 or later
	 * @param releaseMinor    openGauss minor release
	 * @param releaseRevision openGauss revision, or null when unknown
	 */
	public OpenGauss(final int releaseMajor, final int releaseMinor, final Integer releaseRevision) {
		this(releaseMajor, releaseMinor, releaseRevision, OpenGaussSqlCompatibility.PG);
	}

	/**
	 * Creates the dialect for an openGauss release and a database mode that keeps
	 * the PostgreSQL semantics.
	 *
	 * @param releaseMajor     openGauss major release, 5 or later
	 * @param releaseMinor     openGauss minor release
	 * @param releaseRevision  openGauss revision, or null when unknown
	 * @param sqlCompatibility {@code PG} or {@code C}; an {@code A} database uses
	 *                         {@link OpenGaussA} and a {@code B} database
	 *                         {@link OpenGaussB}
	 */
	public OpenGauss(final int releaseMajor, final int releaseMinor, final Integer releaseRevision,
			final OpenGaussSqlCompatibility sqlCompatibility) {
		super(() -> null);
		this.releaseMajor = releaseMajor;
		this.releaseMinor = releaseMinor;
		this.releaseRevision = releaseRevision;
		this.sqlCompatibility = java.util.Objects.requireNonNull(sqlCompatibility, "sqlCompatibility");
		if (sqlCompatibility == OpenGaussSqlCompatibility.A && !(this instanceof OpenGaussA)) {
			throw new IllegalArgumentException("An openGauss A database uses OpenGaussA");
		}
		if (sqlCompatibility == OpenGaussSqlCompatibility.B && !(this instanceof OpenGaussB)) {
			throw new IllegalArgumentException("An openGauss B database uses OpenGaussB");
		}
	}

	/** A SELECT needs no FROM, and openGauss refuses {@code FROM (VALUES(0))} without an alias. */
	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	/**
	 * openGauss runs a SERIALIZABLE transaction as REPEATABLE READ and reports
	 * REPEATABLE READ back to JDBC.
	 */
	@Override
	public boolean isSerializableIsolation() {
		return false;
	}

	/**
	 * openGauss REPEATABLE READ reads one transaction-wide MVCC snapshot, as in
	 * PostgreSQL 9.2.
	 */
	@Override
	public boolean isRepeatableReadSnapshotIsolation() {
		return true;
	}

	/**
	 * Adds the openGauss {@code TINYINT} ({@code int1}), which is unsigned: 0 to
	 * 255, and {@code JSONB}, which PostgreSQL has from 9.4.
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addUTinyInt("TINYINT", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("TINYINT");
			type.addColumnTypeMatcher("INT1");
			enableArray(type);
		});
		getDbDataTypes().addJsonbType(type -> {
			type.setLiteralPrefix("'");
			type.setLiteralSuffix("'::jsonb");
			type.setCastForUpdate(true);
			enableArray(type);
		});
	}

	/** @return the {@code sql_compatibility} of the database */
	public OpenGaussSqlCompatibility getSqlCompatibility() {
		return sqlCompatibility;
	}

	/** @return the openGauss major release */
	public int getReleaseMajor() {
		return releaseMajor;
	}

	/** @return the openGauss minor release */
	public int getReleaseMinor() {
		return releaseMinor;
	}

	/** @return the openGauss revision, or null when unknown */
	public Integer getReleaseRevision() {
		return releaseRevision;
	}

	@Override
	public Map<String, String> getDialectOptions() {
		return Map.of(OpenGaussSqlCompatibility.OPTION_NAME, getSqlCompatibility().name());
	}

	/** Records {@code openGauss} and its release instead of PostgreSQL 9.2. */
	@Override
	public ProductVersionInfo getRecordedProductVersionInfo(final ProductVersionInfo reported) {
		return new ProductVersionInfo().setName(getProductName()).setMajorVersion(releaseMajor)
				.setMinorVersion(releaseMinor).setRevision(releaseRevision);
	}

	@Override
	public String getProductName() {
		return "openGauss";
	}

	@Override
	public String getSimpleName() {
		return "opengauss";
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new OpenGaussCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new OpenGaussSqlFactoryRegistry(this);
	}

	/**
	 * The session operations of row purge: the advisory run lock of PostgreSQL and
	 * the lock wait settings of openGauss. Partition maintenance stays off.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.opengauss.purge.OpenGaussMaintenanceSessionSupport();
	}

	/**
	 * Row purge as on PostgreSQL, in every compatibility mode. See
	 * {@link dev.sqlapp.data.db.dialect.opengauss.purge.OpenGaussRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.opengauss.purge.OpenGaussRowPurgeSupport(this);
	}

	/** Slow query report from {@code dbe_perf.statement}, in every compatibility mode. */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.opengauss.slowquery.OpenGaussSlowQueryReader();
	}

	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		final OpenGauss other = (OpenGauss) obj;
		return releaseMajor == other.releaseMajor && releaseMinor == other.releaseMinor
				&& java.util.Objects.equals(releaseRevision, other.releaseRevision)
				&& getSqlCompatibility() == other.getSqlCompatibility();
	}

	@Override
	public int hashCode() {
		return super.hashCode();
	}

	@Override
	public String toString() {
		return getProductName() + " " + releaseMajor + "." + releaseMinor
				+ (releaseRevision == null ? "" : "." + releaseRevision) + " (" + getSqlCompatibility() + ")";
	}

	@Override
	public boolean supportsTableRename() {
		return false;
	}
}
