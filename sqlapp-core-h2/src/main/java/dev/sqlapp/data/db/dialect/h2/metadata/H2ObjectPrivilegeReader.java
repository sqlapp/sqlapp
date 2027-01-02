/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-h2.
 *
 * sqlapp-core-h2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-h2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-h2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.h2.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.information_schema.metadata.ISObjectPrivilegeReader;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * INFORMATION_SCHEMAの権限読み込みクラス
 * 
 * @author satoh
 *
 */
public class H2ObjectPrivilegeReader extends ISObjectPrivilegeReader {

	protected H2ObjectPrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	/**
	 * H2 reports IS_GRANTABLE for every right of an administrator. It has no GRANT
	 * OPTION, so this is not a property of the grant.
	 */
	@Override
	protected ObjectPrivilege createPrivilege(ExResultSet rs) throws SQLException {
		return super.createPrivilege(rs).setGrantable(false);
	}
}
