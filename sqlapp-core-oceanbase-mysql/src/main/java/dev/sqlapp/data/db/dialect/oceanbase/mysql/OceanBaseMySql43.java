/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql;

import dev.sqlapp.data.db.datatype.AbstractNoSizeType;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.schemas.Column;

/**
 * OceanBase 4.3 and later 4.x MySQL-mode tenant: {@link OceanBaseMySql42} with
 * INVISIBLE columns, {@code VECTOR(n)} and {@code ROARINGBITMAP} types,
 * materialized views, column groups, heap tables, and MySQL-compatible
 * temporary tables used by staging bulk upsert, SCD2 snapshot and Transform.
 */
public class OceanBaseMySql43 extends OceanBaseMySql42 {
	private static final long serialVersionUID = 1L;

	/** Creates the OceanBase 4.3+ MySQL-mode dialect. */
	public OceanBaseMySql43() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/**
	 * Creates the OceanBase 4.3+ MySQL-mode dialect with the requested TINYINT(1)
	 * mapping.
	 *
	 * @param mapping TINYINT(1) mapping
	 */
	public OceanBaseMySql43(final MySqlTinyInt1Mapping mapping) {
		super(mapping);
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addVector();
		final var vector = getDbDataTypes().getDbType(DataType.VECTOR);
		vector.setLiteral("'", "'");
		vector.addColumnTypeMatcher(new RegexColumnTypeMatcher("VECTOR\\s*(?:\\(\\s*(?<dim>\\d+)\\s*\\))?",
				(matcher, info) -> {
					final String dim = matcher.group("dim");
					if (dim != null) {
						info.setLength(dim);
					}
				}));
		getDbDataTypes().register(new RoaringBitmapType());
	}

	@Override
	public MySql565SqlBuilder createSqlBuilder() {
		return new MySql565SqlBuilder(this) {
			private static final long serialVersionUID = 1L;

			@Override
			protected MySqlSqlBuilder typeDefinition(final Column column) {
				if (column.getDataType() == DataType.VECTOR) {
					final Integer dimension = column.getVectorDimension() != null ? column.getVectorDimension()
							: (column.getLength() != null ? column.getLength().intValue() : null);
					if (dimension == null || dimension < 1) {
						throw new IllegalArgumentException(
								"OceanBase VECTOR column requires a positive dimension: " + column.getName());
					}
					return _add("VECTOR(")._add(dimension)._add(")");
				}
				if ("ROARINGBITMAP".equalsIgnoreCase(column.getDataTypeName())) {
					return _add("ROARINGBITMAP");
				}
				return super.typeDefinition(column);
			}
		};
	}

	private static final class RoaringBitmapType extends AbstractNoSizeType<RoaringBitmapType> {
		private static final long serialVersionUID = 1L;

		private RoaringBitmapType() {
			setDataType(DataType.OTHER);
			initialize("ROARINGBITMAP");
			setCreateFormat("ROARINGBITMAP");
		}
	}
}
