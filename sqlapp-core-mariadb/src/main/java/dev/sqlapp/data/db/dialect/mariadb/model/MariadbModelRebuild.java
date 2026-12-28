/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;

import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelRebuild;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/**
 * MariaDB structural rebuild dependency and loss inventory. MariaDB has no
 * {@code INFORMATION_SCHEMA.VIEW_TABLE_USAGE}, so view dependencies are
 * resolved conservatively from {@code INFORMATION_SCHEMA.VIEWS} definitions.
 */
final class MariadbModelRebuild extends MySqlModelRebuild {
	@Override
	protected void readDependencies(Connection connection, boolean fold) throws SQLException {
		List<Definition> views = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT TABLE_SCHEMA,TABLE_NAME,VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS"
								+ " WHERE TABLE_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys')"
								+ " ORDER BY TABLE_SCHEMA,TABLE_NAME")) {
			while (rows.next())
				views.add(new Definition(rows.getString(1), rows.getString(2), rows.getString(3)));
		}
		if (views.isEmpty())
			return;
		List<Definition> relations = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT TABLE_SCHEMA,TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
								+ " WHERE TABLE_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys')"
								+ " ORDER BY TABLE_SCHEMA,TABLE_NAME")) {
			while (rows.next())
				relations.add(new Definition(rows.getString(1), rows.getString(2), null));
		}
		UnaryOperator<String> key = fold ? s -> s.toLowerCase(Locale.ROOT) : UnaryOperator.identity();
		for (var view : views)
			for (var relation : relations) {
				if (key.apply(view.schema()).equals(key.apply(relation.schema()))
						&& key.apply(view.name()).equals(key.apply(relation.name())))
					continue;
				if (MigrationModelViewReferences.mentions(view.sql(), relation, view.schema(), key))
					addDependency(relation.schema(), relation.name(), view.schema(), view.name(), fold);
			}
	}
}
