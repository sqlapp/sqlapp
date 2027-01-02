/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird;

import java.util.function.Supplier;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DecimalFloatType;
import dev.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.properties.DataTypeLengthProperties;

/** Firebird 4.0 types, retaining the compatible 3.0 metadata readers. */
public class Firebird40 extends Firebird30 {
	@Override
	protected dev.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final dev.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 4, true, null);
	}

	@Override
	public dev.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
		return new dev.sqlapp.data.db.dialect.firebird.metadata.Firebird40CatalogReader(this);
	}

	/** Firebird 4.0+ supports single-row {@code MERGE ... RETURNING}. */
	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public String handleMergeReturningSql(final dev.sqlapp.data.schemas.Table table,
			final java.util.List<dev.sqlapp.data.schemas.Column> returningColumns, final String targetTableAlias,
			final String sql) {
		return sql + "\nRETURNING " + formatReturningColumns(returningColumns, null);
	}

	private static final long serialVersionUID = 1L;

	protected Firebird40(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/** Index maintenance with the statistics of gstat and ALTER INDEX. */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.firebird.maintenance.FirebirdIndexMaintenanceSupport();
	}

	/** The run lock of maintenance, in this JVM, and the lock timeout of the transactions. */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.firebird.purge.FirebirdMaintenanceSessionSupport();
	}

	/**
	 * Row purge by {@code DELETE ... ROWS ?}. See
	 * {@link dev.sqlapp.data.db.dialect.firebird.purge.FirebirdRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.firebird.purge.FirebirdRowPurgeSupport(this, false);
	}

	@Override
	public boolean setDbType(String productDataType, Long lengthOrPrecision, Integer scale,
			DataTypeLengthProperties<?> column) {
		boolean matched = super.setDbType(productDataType, lengthOrPrecision, scale, column);
		if (matched && "INT128".equalsIgnoreCase(productDataType.trim())) {
			column.setDataTypeName("INT128");
			column.setLength(38L);
			column.setScale(0);
		}
		return matched;
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addDecimal(type -> {
			type.setDefaultPrecision(9).setDefaultScale(0).setMaxPrecision(38).setMaxScale(38);
			type.addColumnTypeMatcher(new RegexColumnTypeMatcher("INT128", (matcher, information) -> {
				information.setDataTypeName("INT128");
				information.setLength(38L);
			}));
		});
		getDbDataTypes()
				.addNumeric(type -> type.setDefaultPrecision(9).setDefaultScale(0).setMaxPrecision(38).setMaxScale(38));
		getDbDataTypes().addDecimalFloat("DECFLOAT");
		DecimalFloatType.class.cast(getDbDataTypes().getDbType(DataType.DECIMALFLOAT)).setDefaultPrecision(34)
				.setMaxPrecision(34);
		getDbDataTypes().addBinary("BINARY", 32767, type -> {
		});
		getDbDataTypes().addVarBinary("VARBINARY", 32765, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("BINARY\\s+VARYING", ""));
		});
		getDbDataTypes().getDbType(DataType.REAL).clearColumnTypeMatchers().addColumnTypeMatcher(
				new RegexColumnTypeMatcher("(?:FLOAT|REAL)|FLOAT\\s*\\(\\s*(?:[1-9]|1[0-9]|2[0-4])\\s*\\)"));
		getDbDataTypes().getDbType(DataType.DOUBLE).setColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION")
				.addColumnTypeMatcher(new RegexColumnTypeMatcher("FLOAT\\s*\\(\\s*(?:2[5-9]|[34][0-9]|5[0-3])\\s*\\)"));
		getDbDataTypes().addTimeWithTimeZone("TIME WITH TIME ZONE", type -> type.setCreateFormat("TIME WITH TIME ZONE")
				.setDefaultPrecision(FRACTIONAL_DIGITS).setMaxPrecision(FRACTIONAL_DIGITS));
		getDbDataTypes().addTimestampWithTimeZone("TIMESTAMP WITH TIME ZONE",
				type -> type.setCreateFormat("TIMESTAMP WITH TIME ZONE").setDefaultPrecision(FRACTIONAL_DIGITS)
						.setMaxPrecision(FRACTIONAL_DIGITS));
	}
}
