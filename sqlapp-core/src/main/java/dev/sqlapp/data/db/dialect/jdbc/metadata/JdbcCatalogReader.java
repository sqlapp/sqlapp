/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.jdbc.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.AssemblyReader;
import dev.sqlapp.data.db.metadata.DirectoryReader;
import dev.sqlapp.data.db.metadata.PartitionFunctionReader;
import dev.sqlapp.data.db.metadata.PartitionSchemeReader;
import dev.sqlapp.data.db.metadata.PublicDbLinkReader;
import dev.sqlapp.data.db.metadata.PublicSynonymReader;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.db.metadata.RolePrivilegeReader;
import dev.sqlapp.data.db.metadata.RoleReader;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.db.metadata.UserPrivilegeReader;
import dev.sqlapp.data.db.metadata.UserReader;

/**
 * JDBCのカタログ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class JdbcCatalogReader extends AbstractJdbcCatalogReader {

	public JdbcCatalogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableSpaceReader newTableSpaceReader() {
		return null;
	}

	@Override
	protected DirectoryReader newDirectoryReader() {
		return null;
	}

	@Override
	protected PartitionFunctionReader newPartitionFunctionReader() {
		return null;
	}

	@Override
	protected PartitionSchemeReader newPartitionSchemeReader() {
		return null;
	}

	@Override
	protected AssemblyReader newAssemblyReader() {
		return null;
	}

	@Override
	protected UserReader newUserReader() {
		return null;
	}

	@Override
	protected RoleReader newRoleReader() {
		return null;
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected UserPrivilegeReader newUserPrivilegeReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected RoleMemberReader newRoleMemberReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected RolePrivilegeReader newRolePrivilegeReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected SettingReader newSettingReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected PublicDbLinkReader newPublicDbLinkReader() {
		return null;
	}

	@Override
	protected PublicSynonymReader newPublicSynonymReader() {
		return null;
	}
}
