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

package dev.sqlapp.data.db.dialect.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.db.dialect.mysql.MySql576;
import dev.sqlapp.data.db.dialect.mysql.MySql803;
import dev.sqlapp.data.db.dialect.mysql.MySql8013;
import dev.sqlapp.data.db.dialect.mysql.MySql8023;

/**
 * MySqlのカタログ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class MySqlCatalog570Reader extends MySqlCatalog564Reader {
	@Override
	protected TableSpaceReader newTableSpaceReader() {
		final var dialect = getDialect();
		if (!"MySQL".equalsIgnoreCase(dialect.getProductName())
				|| !(dialect instanceof MySql576)) return null;
		if (dialect instanceof MySql8023) return new MySqlTableSpace8023Reader(dialect);
		if (dialect instanceof MySql8013) return new MySqlTableSpace8013Reader(dialect);
		if (dialect instanceof MySql803) return new MySqlTableSpace803Reader(dialect);
		return new MySqlTableSpaceReader(dialect);
	}

	public MySqlCatalog570Reader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new MySqlSchema570Reader(this.getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new MySqlSetting570Reader(this.getDialect());
	}
}
