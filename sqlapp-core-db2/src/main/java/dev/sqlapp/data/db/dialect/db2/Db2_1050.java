/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-db2.
 *
 * sqlapp-core-db2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-db2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-db2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.db2;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.metadata.Db2_1050CatalogReader;
import dev.sqlapp.data.db.dialect.db2.sql.Db2_1050SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * DB2固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class Db2_1050 extends Db2_1010 {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -7536431030146748711L;

	/**
	 * コンストラクタ
	 * 
	 * @param nextVersionDialectSupplier
	 */
	public Db2_1050(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new Db2_1050CatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Db2_1050SqlFactoryRegistry(this);
	}

	@Override
	public Db2SqlBuilder createSqlBuilder() {
		return super.createSqlBuilder();
	}

	/**
	 * {@code VARCHAR(n CODEUNITS32)} declares a character length (Db2 10.5 and
	 * later, Unicode databases).
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.DECLARED_UNIT;
	}

	/**
	 * Declares {@code CODEUNITS32}, which counts Unicode characters like Oracle
	 * {@code CHAR} semantics.
	 */
	@Override
	public void declareCharacterLength(final dev.sqlapp.data.schemas.Column column) {
		column.setStringUnits("CODEUNITS32");
		column.setCharacterSemantics((dev.sqlapp.data.schemas.CharacterSemantics) null);
	}
}
