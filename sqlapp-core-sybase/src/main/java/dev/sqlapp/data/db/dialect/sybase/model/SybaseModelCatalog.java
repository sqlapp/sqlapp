/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.model;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sybase.metadata.SybaseUtils;
import dev.sqlapp.data.schemas.Column;

/**
 * SAP ASE catalog reads of sqlapp Transform. Relations are read for the
 * requested names in two queries and columns for one object in one query, so no
 * SELECT is issued per column.
 */
final class SybaseModelCatalog {
	private SybaseModelCatalog() {
	}

	/** A relation owned by the connection user. */
	record Output(String name, int id, String type, List<String> unsafe, List<String> primaryKey) {
		boolean table() {
			return "U".equals(type);
		}

		boolean view() {
			return "V".equals(type);
		}
	}

	/** A column as the catalog stores it; {@code shape} compares structures. */
	record StoredColumn(String name, String typeName, long length, Integer precision, Integer scale, boolean nullable,
			boolean identity, boolean computed, int ncharSize) {
		String shape(boolean nullability) {
			return name + ":" + typeName.toLowerCase(Locale.ROOT) + "(" + length + "," + precision + "," + scale + ")"
					+ (nullability ? nullable ? ":NULL" : ":NOT NULL" : "") + (identity ? ":IDENTITY" : "")
					+ (computed ? ":COMPUTED" : "");
		}

		/**
		 * The Schema column of this type, or one with a null data type when sqlapp
		 * cannot represent it.
		 */
		Column column(Dialect dialect) {
			Column column = new Column(name);
			String type = typeName.strip().toUpperCase(Locale.ROOT);
			if (type.equals("SYSNAME") || type.equals("LONGSYSNAME"))
				type = "VARCHAR";
			Long max = SybaseUtils.getMaxLength(type, length, ncharSize);
			Long typeLength = SybaseUtils.getTypeLength(type, max, precision == null ? null : precision.longValue());
			if (!dialect.setDbType(type, typeLength, scale, column))
				column.setDataType((DataType) null);
			column.setNullable(nullable);
			return column;
		}
	}

	/**
	 * Tables and views among the names that the connection user owns, with the
	 * features that sqlapp Transform must not overwrite and their primary keys.
	 */
	static List<Output> read(Connection connection, List<String> names) throws SQLException {
		String in = String.join(", ", Collections.nCopies(names.size(), "?"));
		Map<String, List<String>> keys = new HashMap<>();
		// index_col yields NULL past the last key column; syscolumns only numbers them.
		try (var statement = connection.prepareStatement("""
				SELECT o.name, c.colid, index_col(o.name, i.indid, c.colid, o.uid)
				FROM sysobjects o
				JOIN sysindexes i ON i.id = o.id AND (i.status & 2048) = 2048
				JOIN syscolumns c ON c.id = o.id
				WHERE o.uid = user_id() AND o.name IN (%s) AND index_col(o.name, i.indid, c.colid, o.uid) IS NOT NULL
				ORDER BY o.name, c.colid""".formatted(in))) {
			bind(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					keys.computeIfAbsent(rows.getString(1), k -> new ArrayList<>()).add(rows.getString(3));
			}
		}
		List<Output> result = new ArrayList<>();
		// A trigger row keeps the id of its table in deltrig.
		try (var statement = connection.prepareStatement("""
				SELECT o.name, o.id, o.type,
				  (SELECT COUNT(*) FROM sysobjects g WHERE g.type = 'TR' AND g.deltrig = o.id),
				  (SELECT COUNT(*) FROM sysreferences r WHERE r.reftabid = o.id AND r.tableid <> o.id),
				  (SELECT COUNT(*) FROM syscolumns c WHERE c.id = o.id
				    AND ((c.status & 128) = 128 OR (ISNULL(c.status2, 0) & 16) = 16))
				FROM sysobjects o WHERE o.uid = user_id() AND o.name IN (%s)""".formatted(in))) {
			bind(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					List<String> unsafe = new ArrayList<>();
					if (rows.getLong(4) != 0)
						unsafe.add("triggers");
					if (rows.getLong(5) != 0)
						unsafe.add("incoming foreign keys");
					if (rows.getLong(6) != 0)
						unsafe.add("identity or computed columns");
					String name = rows.getString(1);
					result.add(new Output(name, rows.getInt(2), rows.getString(3).strip(), List.copyOf(unsafe),
							List.copyOf(keys.getOrDefault(name, List.of()))));
				}
			}
		}
		return result;
	}

	/** The id of a relation the connection user owns, or 0. */
	static int id(Connection connection, String name) throws SQLException {
		try (var statement = connection
				.prepareStatement("SELECT id FROM sysobjects WHERE uid = user_id() AND name = ?")) {
			statement.setString(1, name);
			try (var rows = statement.executeQuery()) {
				return rows.next() ? rows.getInt(1) : 0;
			}
		}
	}

	/** Columns of a relation in the current database, in column order. */
	static List<StoredColumn> columns(Connection connection, int id) throws SQLException {
		try (var statement = connection.prepareStatement(columnQuery("") + "c.id = ? ORDER BY c.colid")) {
			statement.setInt(1, id);
			return columns(statement);
		}
	}

	/** Columns of a temporary table of this session, in column order. */
	static List<StoredColumn> temporaryColumns(Connection connection, String temporary) throws SQLException {
		try (var statement = connection
				.prepareStatement(columnQuery("tempdb..") + "c.id = object_id(?) ORDER BY c.colid")) {
			statement.setString(1, temporary);
			return columns(statement);
		}
	}

	private static String columnQuery(String database) {
		return "SELECT c.name, t.name, c.length, c.prec, c.scale, c.status, ISNULL(c.status2, 0), @@ncharsize FROM "
				+ database + "syscolumns c JOIN " + database + "systypes t ON t.usertype = c.usertype WHERE ";
	}

	private static List<StoredColumn> columns(PreparedStatement statement) throws SQLException {
		List<StoredColumn> result = new ArrayList<>();
		try (var rows = statement.executeQuery()) {
			while (rows.next()) {
				int status = rows.getInt(6);
				result.add(new StoredColumn(rows.getString(1), rows.getString(2).strip(), rows.getLong(3),
						rows.getObject(4) == null ? null : ((Number) rows.getObject(4)).intValue(),
						rows.getObject(5) == null ? null : ((Number) rows.getObject(5)).intValue(), (status & 8) == 8,
						(status & 128) == 128, (rows.getInt(7) & 16) == 16, rows.getInt(8)));
			}
		}
		return result;
	}

	private static void bind(PreparedStatement statement, List<String> names) throws SQLException {
		for (int i = 0; i < names.size(); i++)
			statement.setString(i + 1, names.get(i));
	}
}
