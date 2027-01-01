/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Operators and operator classes read from the server, restored from XML and created again. */
public final class PostgresFamilyOperatorAssertions {

	private static final String OPERATORS = "SELECT concat_ws('|', o.oprnamespace::regnamespace, o.oprname, "
			+ "o.oprleft::regtype, o.oprright::regtype, o.oprcode, o.oprcom::regoperator, o.oprnegate::regoperator, "
			+ "o.oprrest, o.oprjoin, o.oprcanhash, o.oprcanmerge) FROM pg_operator o "
			+ "WHERE o.oprnamespace::regnamespace::text IN ('app', '\"Odd s\"', 'public') ORDER BY 1";

	private static final String CLASSES = "SELECT concat_ws('|', c.opcnamespace::regnamespace, c.opcname, am.amname, "
			+ "c.opcintype::regtype, c.opckeytype::regtype, c.opcdefault, "
			+ "ARRAY(SELECT concat_ws(' ', a.amopstrategy, a.amopopr::regoperator, a.amoplefttype::regtype, "
			+ "a.amoprighttype::regtype) FROM pg_amop a WHERE a.amopfamily = c.opcfamily ORDER BY 1), "
			+ "ARRAY(SELECT concat_ws(' ', p.amprocnum, p.amproc::regprocedure, p.amproclefttype::regtype, "
			+ "p.amprocrighttype::regtype) FROM pg_amproc p WHERE p.amprocfamily = c.opcfamily ORDER BY 1)) "
			+ "FROM pg_opclass c JOIN pg_am am ON am.oid = c.opcmethod "
			+ "WHERE c.opcnamespace::regnamespace::text IN ('app', '\"Odd s\"') ORDER BY 1";

	private PostgresFamilyOperatorAssertions() {
	}

	public static void verifyOperators(Connection connection) throws Exception {
		try (Statement statement = connection.createStatement()) {
			for (String sql : List.of("CREATE SCHEMA app", "CREATE SCHEMA \"Odd s\"",
					"CREATE TYPE \"Odd s\".\"Mood\" AS ENUM ('a')",
					"CREATE FUNCTION \"Odd s\".\"Same\"(int, int) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 = $2'",
					"CREATE FUNCTION app.less(int, int) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 < $2'",
					"CREATE FUNCTION app.empty(int[]) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 IS NULL'",
					"CREATE FUNCTION app.has(\"Odd s\".\"Mood\", \"Odd s\".\"Mood\"[]) RETURNS bool LANGUAGE sql "
							+ "IMMUTABLE AS 'SELECT $1 = ANY ($2)'",
					"CREATE OPERATOR app.=== (PROCEDURE = \"Odd s\".\"Same\", LEFTARG = int, RIGHTARG = int, "
							+ "COMMUTATOR = OPERATOR(app.===), NEGATOR = OPERATOR(app.!==), RESTRICT = eqsel, "
							+ "JOIN = eqjoinsel, HASHES, MERGES)",
					"CREATE OPERATOR app.!== (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
							+ "NEGATOR = OPERATOR(app.===), RESTRICT = neqsel, JOIN = neqjoinsel)",
					"CREATE OPERATOR app.<<< (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
							+ "COMMUTATOR = OPERATOR(\"Odd s\".>>>))",
					"CREATE OPERATOR \"Odd s\".>>> (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
							+ "COMMUTATOR = OPERATOR(app.<<<))",
					"CREATE OPERATOR app.!!! (PROCEDURE = app.empty, RIGHTARG = int[])",
					"CREATE OPERATOR app.~~~ (PROCEDURE = app.has, LEFTARG = \"Odd s\".\"Mood\", "
							+ "RIGHTARG = \"Odd s\".\"Mood\"[])")) {
				statement.execute(sql);
			}
			int count = 6;
			if (connection.getMetaData().getDatabaseMajorVersion() < 14) {
				statement.execute("CREATE OPERATOR app.### (PROCEDURE = app.empty, LEFTARG = int[])");
				count++;
			}
			recreate(connection, statement, OPERATORS, count, Schema::getOperators, List.of());
		}
	}

	public static void verifyOperatorClasses(Connection connection) throws Exception {
		try (Statement statement = connection.createStatement()) {
			for (String sql : List.of("CREATE SCHEMA app", "CREATE SCHEMA \"Odd s\"",
					"CREATE TYPE \"Odd s\".\"Mood\" AS ENUM ('a')",
					"CREATE FUNCTION \"Odd s\".\"Cmp\"(int, int) RETURNS int LANGUAGE sql IMMUTABLE AS "
							+ "'SELECT CASE WHEN $1 > $2 THEN 1 WHEN $1 < $2 THEN -1 ELSE 0 END'",
					"CREATE OPERATOR app.=== (PROCEDURE = int4eq, LEFTARG = int, RIGHTARG = int)",
					"CREATE OPERATOR CLASS app.int_ops FOR TYPE int USING btree AS OPERATOR 1 <, OPERATOR 2 <=, "
							+ "OPERATOR 3 app.===, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 \"Odd s\".\"Cmp\"(int, int)",
					"CREATE OPERATOR CLASS app.array_ops FOR TYPE int[] USING gin AS "
							+ "OPERATOR 1 && (anyarray, anyarray), OPERATOR 2 @> (anyarray, anyarray), "
							+ "FUNCTION 1 btint4cmp(int, int), FUNCTION 2 ginarrayextract(anyarray, internal, internal), "
							+ "FUNCTION 3 ginqueryarrayextract(anyarray, internal, int2, internal, internal, internal, internal), "
							+ "FUNCTION 4 ginarrayconsistent(internal, int2, anyarray, int4, internal, internal, internal, internal), "
							+ "STORAGE int",
					"CREATE OPERATOR CLASS app.point_ops FOR TYPE point USING gist AS OPERATOR 1 <<, "
							+ "OPERATOR 28 <@ (point, box), "
							+ "FUNCTION 1 gist_point_consistent(internal, point, smallint, oid, internal), "
							+ "FUNCTION 2 gist_box_union(internal, internal), FUNCTION 3 gist_point_compress(internal), "
							+ "FUNCTION 5 gist_box_penalty(internal, internal, internal), "
							+ "FUNCTION 6 gist_box_picksplit(internal, internal), "
							+ "FUNCTION 7 gist_box_same(box, box, internal), STORAGE box",
					"CREATE OPERATOR CLASS app.prefix_ops FOR TYPE text USING spgist AS OPERATOR 1 ~<~, "
							+ "FUNCTION 1 spg_text_config(internal, internal), FUNCTION 2 spg_text_choose(internal, internal), "
							+ "FUNCTION 3 spg_text_picksplit(internal, internal), "
							+ "FUNCTION 4 spg_text_inner_consistent(internal, internal), "
							+ "FUNCTION 5 spg_text_leaf_consistent(internal, internal)",
					"CREATE OPERATOR CLASS \"Odd s\".\"Mood ops\" DEFAULT FOR TYPE \"Odd s\".\"Mood\" USING hash AS "
							+ "OPERATOR 1 = (anyenum, anyenum), FUNCTION 1 hashenum(anyenum)")) {
				statement.execute(sql);
			}
			// the server keeps the family of a dropped class, with the members bound to the family
			recreate(connection, statement, CLASSES, 5, Schema::getOperatorClasses,
					List.of("DROP OPERATOR FAMILY app.int_ops USING btree", "DROP OPERATOR FAMILY app.array_ops USING gin",
							"DROP OPERATOR FAMILY app.point_ops USING gist",
							"DROP OPERATOR FAMILY app.prefix_ops USING spgist",
							"DROP OPERATOR FAMILY \"Odd s\".\"Mood ops\" USING hash"));

			for (String sql : List.of("CREATE SCHEMA shared", "CREATE OPERATOR FAMILY shared.both USING btree",
					"CREATE OPERATOR CLASS shared.i4 FOR TYPE int4 USING btree FAMILY shared.both AS OPERATOR 1 <, "
							+ "OPERATOR 2 <=, OPERATOR 3 =, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 btint4cmp(int4, int4)",
					"CREATE OPERATOR CLASS shared.i8 FOR TYPE int8 USING btree FAMILY shared.both AS OPERATOR 1 <, "
							+ "OPERATOR 2 <=, OPERATOR 3 =, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 btint8cmp(int8, int8)")) {
				statement.execute(sql);
			}
			for (var operatorClass : read(connection).getSchemas().get("shared").getOperatorClasses()) {
				assertEquals(5, operatorClass.getOperatorFamilies().size(), operatorClass.getName());
				assertEquals(1, operatorClass.getFunctionFamilies().size(), operatorClass.getName());
			}
		}
	}

	private static void recreate(Connection connection, Statement statement, String query, int count,
			Function<Schema, ? extends Iterable<? extends DbCommonObject<?>>> objects, List<String> afterDrop)
			throws Exception {
		List<String> before = rows(statement, query);
		assertEquals(count, before.size(), before.toString());
		Catalog catalog = SchemaUtils.readXml(new StringReader(read(connection).asXml()));
		SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		execute(statement, registry, catalog, objects, SqlType.DROP);
		assertEquals(List.of(), rows(statement, query));
		for (String sql : afterDrop) {
			statement.execute(sql);
		}
		execute(statement, registry, catalog, objects, SqlType.CREATE);
		assertEquals(before, rows(statement, query));
	}

	private static Catalog read(Connection connection) throws SQLException {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader();
		String name = connection.getCatalog();
		reader.setCatalogName(name);
		return reader.getAllFull(connection).stream().filter(c -> name.equals(c.getName())).findFirst().orElseThrow();
	}

	private static void execute(Statement statement, SqlFactoryRegistry registry, Catalog catalog,
			Function<Schema, ? extends Iterable<? extends DbCommonObject<?>>> objects, SqlType type) {
		for (String schema : List.of("app", "Odd s")) {
			for (DbCommonObject<?> object : objects.apply(catalog.getSchemas().get(schema))) {
				for (SqlOperation operation : registry.createSql(object, type)) {
					try {
						statement.execute(operation.getSqlText());
					} catch (SQLException e) {
						throw new AssertionError(operation.getSqlText(), e);
					}
				}
			}
		}
	}

	private static List<String> rows(Statement statement, String query) throws SQLException {
		List<String> result = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(query)) {
			while (rs.next()) {
				result.add(rs.getString(1));
			}
		}
		return result;
	}
}
