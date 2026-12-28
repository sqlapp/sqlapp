/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

class JdbcJsonReadTest {
	@Test
	void jsonUsesDriverTextInsteadOfSerializingBytesOrWrappers() throws Exception {
		List<String> calls = new ArrayList<>();
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ResultSet.class},
				(proxy, method, args) -> {
					calls.add(method.getName());
					return method.getName().equals("getString") ? "{\"a\":1}" : new byte[] {1, 2, 3};
				});
		for (DataType type : List.of(DataType.JSON, DataType.JSONB)) {
			assertEquals("{\"a\":1}", JdbcHandlerUtils.readColumn(rows, 1, new Column("body").setDataType(type)));
		}
		assertEquals(List.of("getString", "getString"), calls);
	}

	@Test
	void otherColumnsAndNullKeepTheirExistingMeaning() throws Exception {
		Object expected = new byte[] {1};
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ResultSet.class},
				(proxy, method, args) -> method.getName().equals("getObject") ? expected : null);
		assertSame(expected, JdbcHandlerUtils.readColumn(rows, 1, new Column("body").setDataType(DataType.BLOB)));
		assertNull(JdbcHandlerUtils.readColumn(rows, 1, new Column("body").setDataType(DataType.JSON)));
		assertSame(expected, JdbcHandlerUtils.readColumn(rows, 1,
				new Column("body").setDataType(DataType.JSON).setArrayDimension(1)));
	}
}
