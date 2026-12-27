/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.hsql;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.hsql.sql.Hsql2SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.jdbc.sql.CorrelationStrategy;

public class Hsql2_0_0 extends Hsql {
	@Override
	protected dev.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final dev.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 6, false, null);
	}

	static final long MAX_LOB_LENGTH = 1024L * 1024 * 1024 * 1024;
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 343690471806596981L;

	protected Hsql2_0_0(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
		registerLobTypes(Integer.MAX_VALUE);
		registerLobTypes(MAX_LOB_LENGTH);
		// BINARY(n): fixed length and zero padded, distinct from VARBINARY.
		getDbDataTypes().addBinary("BINARY", Integer.MAX_VALUE, type -> {
			type.setDefaultLength(1);
			type.setLiteral("X'", "'");
		});
		// Time With Time Zone
		getDbDataTypes().addTimeWithTimeZone(type -> {
			type.setCompactOffset().setLiteral("TIME '", "'")
					.setDefaultValueLiteral(getCurrentTimeWithTimeZoneFunction()).setMaxPrecision(9)
					.setDefaultPrecision(0);
		});
		// Timestamp With Time Zone
		getDbDataTypes().addTimestampWithTimeZone(type -> {
			type.setCompactOffset().setLiteral("TIMESTAMP '", "'")
					.setDefaultValueLiteral(getCurrentTimestampWithTimeZoneFunction())
					.setMaxPrecision(9).setDefaultPrecision(6);
		});
		for (var type : dev.sqlapp.data.db.datatype.DataType.values()) {
			if (type.getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL
					&& type != dev.sqlapp.data.db.datatype.DataType.INTERVAL
					&& type != dev.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY)
				getDbDataTypes().addStandardInterval(type, 9, 9, 0);
		}
	}

	/**
	 * Interval values use the interval handler's literal.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY) {
			@Override
			public String getSqlValueDefinition(final dev.sqlapp.data.schemas.Column column, final Object value) {
				if (column.getDataType() != null
						&& column.getDataType().getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL) {
					var handler = (dev.sqlapp.data.db.datatype.StandardIntervalJdbcTypeHandler) getDbDataTypes()
							.getDbTypeStrict(column.getDataType()).getJdbcTypeHandler();
					return handler.literal(value, column);
				}
				return super.getSqlValueDefinition(column, value);
			}
		};
	}

	private void registerLobTypes(long maximum) {
		getDbDataTypes().addClob(maximum, type -> {
			type.setDefaultLength(1024L * 1024 * 1024);
			type.addColumnTypeMatcher("CHARACTER LARGE OBJECT");
			type.setCreateFormat("CLOB(", ")");
		});
		getDbDataTypes().addBlob("BLOB", maximum, type -> {
			type.setDefaultLength(1024L * 1024 * 1024);
			type.addColumnTypeMatcher("BINARY LARGE OBJECT");
			type.setCreateFormat("BLOB(", ")");
		});
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.HSQL#hashCode()
	 */
	@Override
	public int hashCode() {
		return super.hashCode() + 1;
	}

	/**
	 * 同値判定
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Hsql2SqlFactoryRegistry(this);
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public CorrelationStrategy getCorrelationStrategy() {
		return CorrelationStrategy.BY_KEY;
	}

	@Override
	public boolean supportsStandardOffsetFetchRows() {
		return true;
	}

	@Override
	public boolean supportsRowValueComparison() {
		return true;
	}

	@Override
	public boolean supportsRowValueComparisonWithParameters() {
		return false;
	}

	/**
	 * HSQLDB 2.0+ {@code MERGE INTO ... USING ... ON}; HSQLDB 1.8 has no MERGE.
	 */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	@Override
	public dev.sqlapp.data.db.dialect.ConstraintStateSupport getConstraintEnforcementSupport(dev.sqlapp.data.schemas.Constraint constraint) {
		if (supportsNonEnforcedConstraint(constraint)) return dev.sqlapp.data.db.dialect.ConstraintStateSupport.MUTABLE;
		return constraint instanceof dev.sqlapp.data.schemas.UniqueConstraint
				? dev.sqlapp.data.db.dialect.ConstraintStateSupport.ALWAYS_TRUE
				: dev.sqlapp.data.db.dialect.ConstraintStateSupport.UNKNOWN;
	}

	@Override
	public dev.sqlapp.data.db.dialect.ConstraintStateSupport getConstraintValidationSupport(dev.sqlapp.data.schemas.Constraint constraint) {
		return constraint instanceof dev.sqlapp.data.schemas.UniqueConstraint
				? dev.sqlapp.data.db.dialect.ConstraintStateSupport.ALWAYS_TRUE
				: dev.sqlapp.data.db.dialect.ConstraintStateSupport.UNKNOWN;
	}
}
