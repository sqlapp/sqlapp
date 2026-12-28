/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.Map;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerIndexOptions;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AddObjectDetail;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.OnOffType;

public class SqlServer2005CreateIndexFactory extends SqlServerCreateIndexFactory {

	@Override
	public boolean handlesIncludes(final Index index) {
		return true;
	}

	@Override
	protected void addObjectDetailAfter(final Index obj, final Table table, final SqlServerSqlBuilder builder) {
		addIncludes(obj, table, builder);
		addIncludesAfter(obj, table, builder);
		addIndexWithOption(obj, table, builder);
		addPartitioning(obj, table, builder);
	}

	protected void addIncludes(final Index obj, final Table table, final SqlServerSqlBuilder builder) {
		if (!CommonUtils.isEmpty(obj.getIncludedColumns())) {
			builder.lineBreak().include().space().brackets(() -> {
				builder.space();
				builder.names(obj.getIncludedColumns());
				builder.space();
			});
		}
	}

	protected void addIncludesAfter(final Index obj, final Table table, final SqlServerSqlBuilder builder) {
	}

	@Override
	protected Map<String, String> createIndexWithOption(final Index obj, final Table table) {
		final Map<String, String> map = super.createIndexWithOption(obj, table);
		String key = SqlServerIndexOptions.IGNORE_DUP_KEY.toString();
		String val = obj.getSpecifics().get(key);
		if (val != null) {
			map.put(key, val);
		}
		key = SqlServerIndexOptions.STATISTICS_NORECOMPUTE.toString();
		val = obj.getSpecifics().get(key);
		if (val != null) {
			map.put(key, val);
		}
		String online = obj.getSpecifics().get("ONLINE");
		if (online != null) {
			OnOffType option = OnOffType.parse(online);
			map.put("ONLINE", option.toString());
		}
		return map;
	}

	protected void addPartitioning(final Index obj, final Table table, final SqlServerSqlBuilder builder) {
		if (obj.getPartitioning() != null) {
			final AddObjectDetail<Partitioning, SqlServerSqlBuilder> addObjectDetail = this
					.getAddObjectDetail(obj.getPartitioning(), SqlType.CREATE);
			if (addObjectDetail != null) {
				addObjectDetail.addObjectDetail(obj.getPartitioning(), builder);
			}
		} else {
			String filegroup = obj.getSpecifics()
					.get(dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2000IndexReader.FILE_GROUP_NAME);
			if (!CommonUtils.isEmpty(filegroup))
				builder.on()._add("[")._add(filegroup.replace("]", "]]"))._add("]");
		}

	}
}
