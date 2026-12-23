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

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractMergeFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

public class Postgres95MergeFactory extends AbstractMergeFactory<PostgresSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		List<SqlOperation> sqlList = list();
		UniqueConstraint constraint = getUniqueConstraint(table);
		if (constraint == null) {
			return super.createSql(table);
		}
		PostgresSqlBuilder builder = createSqlBuilder();
		builder.insert().into().space().name(table, this.getOptions().isDecorateSchemaName());
		this.addTableComment(table, builder);
		boolean[] first = new boolean[] { true };
		builder.lineBreak();
		builder.brackets(true, () -> {
			for (Column column : table.getColumns()) {
				String def = insertValue(column);
				builder.$if(!CommonUtils.isEmpty(def), () -> {
					builder.lineBreak(!first[0]).comma(!first[0]).name(column);
					addInsertColumnComment(column, builder);
					first[0] = false;
				});
			}
		});
		builder.lineBreak();
		builder.values();
		builder.lineBreak();
		builder.brackets(true, () -> {
			first[0] = true;
			for (Column column : table.getColumns()) {
				String def = insertValue(column);
				builder.$if(!CommonUtils.isEmpty(def), () -> {
					builder.lineBreak(!first[0]);
					builder.comma(!first[0])._add(def);
					first[0] = false;
				});
			}
		});
		builder.lineBreak().on().conflict().on().constraint().name(constraint, false);
		boolean hasUpdates = table.getColumns().stream()
				.anyMatch(column -> !constraint.getColumns().contains(column.getName())
						&& !CommonUtils.isEmpty(updateValue(column)));
		if (!hasUpdates) {
			builder.lineBreak().do_().space()._add("NOTHING");
			addSql(sqlList, builder, SqlType.MERGE, table);
			return sqlList;
		}
		builder.lineBreak().do_().update();
		first[0] = true;
		builder.indent(() -> {
			for (Column column : table.getColumns()) {
				if (constraint.getColumns().contains(column.getName())) {
					continue;
				}
				String def = updateValue(column);
				builder.$if(!CommonUtils.isEmpty(def), () -> {
					builder.lineBreak().set(first[0]).comma(!first[0]).name(column);
					addUpdateColumnComment(column, builder);
					builder.space().eq().space()._add(def);
					first[0] = false;
				});
			}
		});
		addSql(sqlList, builder, SqlType.MERGE, table);
		return sqlList;
	}

	/**
	 * The VALUES entry of an insertable column, or null when it is not inserted.
	 */
	private String insertValue(final Column column) {
		return isInsertable(column) ? this.getValueDefinitionForInsert(column) : null;
	}

	/**
	 * The SET value of an updateable column, or null when the conflict branch must
	 * leave it unchanged, as the standard MERGE branch does.
	 */
	private String updateValue(final Column column) {
		return isUpdateable(column) ? this.getValueDefinitionForUpdate("EXCLUDED.", column) : null;
	}

}
