/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.db.dialect.h2;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Timestamp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class H2DisplayFormatTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	@Test
	void datetimeDisplayFollowsSqlappConfigWhileLiteralStaysStandard() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("H2", 2, 2);
		final Table table = new Table("events");
		final Column dt = new Column("dt").setDataType(DataType.DATETIME);
		final Column sdt = new Column("sdt").setDataType(DataType.SMALLDATETIME);
		table.getColumns().add(dt);
		table.getColumns().add(sdt);
		table.setDialect(dialect);

		final Timestamp ts = Timestamp.valueOf("2026-12-29 10:15:30");
		final String standardLiteral = dialect.getSqlValueDefinition(dt, ts);

		SqlappConfig.setDefault(SqlappConfig.builder().converters(Converters::toIsoDateFormat).build());
		final String expectedIso = SqlappConfig.getDefault().getConverters().convertString(ts.toLocalDateTime());

		assertEquals(standardLiteral, dialect.getSqlValueDefinition(dt, ts));
		assertEquals(expectedIso, dialect.getValueForDisplay(dt, ts));
		assertEquals(expectedIso, dialect.getValueForDisplay(sdt, ts));
	}
}
