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

package dev.sqlapp.data.schemas;

import java.time.LocalDateTime;

public class MaterializedViewLogTest extends AbstractDbObjectTest<MaterializedViewLog> {

	public static MaterializedViewLog getMaterializedViewLog(String name) {
		MaterializedViewLog materializedViewLog = new MaterializedViewLog(name);
		materializedViewLog.setSavePrimaryKey(true).setSaveObjectId(true);
		materializedViewLog.setPurgeStart(LocalDateTime.parse("2011-02-01T22:30:35"));
		materializedViewLog.setMasterTableName("MasterTable");
		materializedViewLog.getColumns().add("ACol");
		materializedViewLog.getColumns().add("BCol");
		materializedViewLog.setRemarks("コメント");
		return materializedViewLog;
	}

	@Override
	protected MaterializedViewLog getObject() {
		return getMaterializedViewLog("MaterializedViewLogName");
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<MaterializedViewLog> getHandler() {
		return getObject().getDbObjectXmlReaderHandler();
	}

	@Override
	protected void testDiffString(MaterializedViewLog obj1, MaterializedViewLog obj2) {
		obj2.setName("b");
		obj2.getColumns().add("CCol");
		obj2.setRemarks("コメントB");
		DbObjectDifference diff = obj1.diff(obj2);
		this.testDiffString(diff);
	}
}
