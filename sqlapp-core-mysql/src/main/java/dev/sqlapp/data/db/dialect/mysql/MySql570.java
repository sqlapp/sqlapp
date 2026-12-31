/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlCatalog570Reader;
import dev.sqlapp.data.db.metadata.CatalogReader;

/**
 * MySql
 * 
 * @author SATOH
 * 
 */
public class MySql570 extends MySql565 {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -752667258642631405L;

	protected MySql570(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
		// JSON
		getDbDataTypes().addJsonType(type -> {
		});
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new MySqlCatalog570Reader(this);
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return "MySQL".equalsIgnoreCase(getProductName())
				? new dev.sqlapp.data.db.dialect.mysql.maintenance.MySqlIndexMaintenanceSupport() : null;
	}

	/** Index-only maintenance on 5.7; the 8.0 branch retains its existing sessions. */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return "MySQL".equalsIgnoreCase(getProductName())
				? new dev.sqlapp.data.db.dialect.mysql.maintenance.MySql57IndexMaintenanceSessionSupport() : null;
	}

	/**
	 * Health check of MySQL itself; products compatible with it do not inherit it.
	 */
	@Override
	public dev.sqlapp.data.db.health.HealthCatalogReader createHealthCatalogReader() {
		return MySql570.class.getPackageName().equals(getClass().getPackageName())
				? new dev.sqlapp.data.db.dialect.mysql.health.MySqlHealthCatalogReader()
				: null;
	}

	/**
	 * Index usage report of MySQL itself; products compatible with it do not
	 * inherit it.
	 */
	@Override
	public dev.sqlapp.data.db.indexusage.IndexUsageReader createIndexUsageReader() {
		return MySql570.class.getPackageName().equals(getClass().getPackageName())
				? new dev.sqlapp.data.db.dialect.mysql.indexusage.MySqlIndexUsageReader()
				: null;
	}

	/**
	 * Slow query report of MySQL itself; products compatible with it do not inherit
	 * it.
	 */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return MySql570.class.getPackageName().equals(getClass().getPackageName())
				? new dev.sqlapp.data.db.dialect.mysql.slowquery.MySqlSlowQueryReader()
				: null;
	}
}
