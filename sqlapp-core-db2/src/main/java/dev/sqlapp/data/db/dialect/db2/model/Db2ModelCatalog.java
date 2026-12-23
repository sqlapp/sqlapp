/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.model;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Db2 LUW catalog queries of the Transform executor. */
final class Db2ModelCatalog {
	private Db2ModelCatalog() {
	}

	/**
	 * One query for the selected relations: name, type, comment and the features
	 * whose write effects sqlapp Transform does not model.
	 *
	 * @param where predicate on alias T with two markers (schema, name) per
	 *              relation
	 */
	static String outputsSql(String where) {
		return """
				SELECT T.TABSCHEMA, T.TABNAME, T.TYPE, T.REMARKS, T.STATUS, T.TEMPORALTYPE, T.CONTROL, T.SECPOLICYID,
				 (SELECT COUNT(*) FROM SYSCAT.REFERENCES R WHERE R.REFTABSCHEMA = T.TABSCHEMA AND R.REFTABNAME = T.TABNAME),
				 (SELECT COUNT(*) FROM SYSCAT.TRIGGERS G WHERE G.TABSCHEMA = T.TABSCHEMA AND G.TABNAME = T.TABNAME),
				 (SELECT COUNT(*) FROM SYSCAT.COLUMNS C WHERE C.TABSCHEMA = T.TABSCHEMA AND C.TABNAME = T.TABNAME
				     AND (C.IDENTITY = 'Y' OR C.GENERATED <> ' ' OR C.HIDDEN <> ' ')),
				 (SELECT COUNT(*) FROM SYSCAT.DATAPARTITIONEXPRESSION P WHERE P.TABSCHEMA = T.TABSCHEMA AND P.TABNAME = T.TABNAME)
				FROM SYSCAT.TABLES T WHERE %s
				"""
				.formatted(where);
	}

	/** Unsupported features of the current row of {@link #outputsSql}. */
	static List<String> unsafe(ResultSet rows) throws SQLException {
		List<String> unsafe = new ArrayList<>();
		if (!"N".equals(strip(rows.getString(5))))
			unsafe.add("a status other than normal (set integrity pending or inoperative)");
		if (!"N".equals(strip(rows.getString(6))))
			unsafe.add("system- or application-period temporal versioning");
		if (!strip(rows.getString(7)).isEmpty())
			unsafe.add("row or column access control");
		if (rows.getInt(8) != 0)
			unsafe.add("a security policy");
		if (rows.getInt(9) != 0)
			unsafe.add("a foreign key that references it");
		if (rows.getInt(10) != 0)
			unsafe.add("triggers");
		if (rows.getInt(11) != 0)
			unsafe.add("identity, generated or hidden columns");
		if (rows.getInt(12) != 0)
			unsafe.add("data partitions");
		return unsafe;
	}

	private static String strip(String value) {
		return value == null ? "" : value.strip();
	}

	/**
	 * Column names, types, lengths and nullability of a relation, from a query that
	 * returns no rows; works for declared temporary tables, which the catalog does
	 * not list.
	 */
	static List<String> shape(Connection connection, String relation) throws SQLException {
		List<String> shape = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM " + relation + " WHERE 1=0")) {
			ResultSetMetaData metadata = rows.getMetaData();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				shape.add(metadata.getColumnName(i) + ":" + metadata.getColumnTypeName(i) + "("
						+ metadata.getPrecision(i) + "," + metadata.getScale(i) + "):"
						+ (metadata.isNullable(i) == ResultSetMetaData.columnNoNulls ? "NOT NULL" : "NULL"));
		}
		return shape;
	}
}
