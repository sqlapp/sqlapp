/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Timestamp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class OracleDisplayFormatTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	@Test
	void oracleDateColumnDisplayPreservesTimeComponent() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Oracle", 19, 0);
		final Table table = new Table("events");
		final Column dateCol = new Column("dt").setDataType(DataType.DATE);
		table.getColumns().add(dateCol);
		table.setDialect(dialect);

		final Timestamp ts = Timestamp.valueOf("2026-12-29 10:15:30");
		assertEquals("2026-12-29 10:15:30", dialect.getValueForDisplay(dateCol, ts));
	}
}
