/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

class MySqlDisplayFormatTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	@Test
	void datetimeDisplayFollowsSqlappConfigWhileLiteralStaysStandard() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("MySQL", 8, 0);
		final Table table = new Table("events");
		final Column dt = new Column("dt").setDataType(DataType.DATETIME);
		table.getColumns().add(dt);
		table.setDialect(dialect);

		final Timestamp ts = Timestamp.valueOf("2026-12-29 10:15:30");
		final String standardLiteral = dialect.getSqlValueDefinition(dt, ts);

		SqlappConfig.setDefault(SqlappConfig.builder().converters(Converters::toIsoDateFormat).build());
		final String expectedIso = SqlappConfig.getDefault().getConverters().convertString(ts.toLocalDateTime());

		assertEquals(standardLiteral, dialect.getSqlValueDefinition(dt, ts));
		assertEquals(expectedIso, dialect.getValueForDisplay(dt, ts));
	}
}
