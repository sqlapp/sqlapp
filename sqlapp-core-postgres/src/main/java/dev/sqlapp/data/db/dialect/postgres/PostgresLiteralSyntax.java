/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres;

import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.schemas.Column;

/**
 * PostgreSQL literals: a string containing a backslash is written as an
 * {@code E'...'} literal, and interval values, including interval arrays and
 * intervals that the text form cannot hold, have their own literals. Later
 * versions extend this class.
 */
public class PostgresLiteralSyntax extends LiteralSyntax {

	/**
	 * @param dialect PostgreSQL dialect
	 */
	public PostgresLiteralSyntax(final Postgres dialect) {
		super(dialect);
	}

	@Override
	public String toStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		checkStringLiteral(value);
		if (value.indexOf('\\') >= 0) {
			return "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
		}
		return "'" + value.replace("'", "''") + "'";
	}

	@Override
	public String getSqlValueDefinition(final Column column, final Object value) {
		if (column.getDataType() != null && column.getArrayDimension() > 0
				&& column.getDataType().getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL) {
			var scalar = column.clone().setArrayDimension(0);
			return value == null ? "NULL"
					: dev.sqlapp.data.db.datatype.IntervalArrays.literal(value,
							dev.sqlapp.data.db.datatype.IntervalArrays.dimensions(value),
							leaf -> getSqlValueDefinition(scalar, leaf)) + "::interval"
							+ "[]".repeat(column.getArrayDimension());
		}
		if (value != null && column.getDataType() != null && column.getArrayDimension() == 0
				&& column.getDataType().getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL) {
			final var interval = PostgresIntervalCodec.decode(value);
			if (interval != null)
				PostgresIntervalCodec.encode(interval, column);
			if (interval != null && PostgresIntervalBinary.required(interval)) {
				var chunk = java.time.Duration.ofHours(Integer.MAX_VALUE);
				if (interval.timePart().isNegative())
					chunk = chunk.negated();
				var first = new dev.sqlapp.data.interval.IntervalValue(interval.months(), interval.days(), chunk);
				var second = new dev.sqlapp.data.interval.IntervalValue(0, 0, interval.timePart().minus(chunk));
				return "(" + super.getSqlValueDefinition(column, first) + " + "
						+ super.getSqlValueDefinition(column, second) + ")";
			}
			return super.getSqlValueDefinition(column, interval);
		}
		return super.getSqlValueDefinition(column, value);
	}
}
