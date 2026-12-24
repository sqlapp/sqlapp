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

package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSequenceFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

public class PostgresCreateSequenceFactory extends AbstractCreateSequenceFactory<PostgresSqlBuilder> {

	@Override
	protected void addDataType(final Sequence obj, PostgresSqlBuilder builder) {
	}

	/** PostgreSQL has no NO CACHE: no cache (0) is CACHE 1. */
	@Override
	protected void addCache(final Sequence obj, PostgresSqlBuilder builder) {
		builder.cache().space()._add(cacheClauseSize(obj));
	}

	/**
	 * @return the CACHE value for the sequence: 1, the minimum and default, for no
	 *         cache ({@code 0}) or the database default ({@code null})
	 */
	static int cacheClauseSize(final Sequence sequence) {
		final Integer size = sequence.getCacheSize();
		if (size != null && size < 0)
			throw new IllegalArgumentException("Sequence " + sequence.getName() + " cacheSize must not be negative");
		return size == null || size < 1 ? 1 : size;
	}

	@Override
	protected void addOptions(final Sequence obj, List<SqlOperation> sqlList) {
		if (obj.getRemarks() != null) {
			PostgresSqlBuilder builder = this.createSqlBuilder();
			builder.comment().on().sequence().space().name(obj, this.getOptions().isDecorateSchemaName()).is()
					.sqlChar(obj.getRemarks());
			addSql(sqlList, builder, SqlType.SET_COMMENT, obj);
		}
	}
}
