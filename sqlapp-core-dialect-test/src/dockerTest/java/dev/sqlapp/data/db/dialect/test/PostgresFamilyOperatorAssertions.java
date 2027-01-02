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

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Operators and operator classes read from the server, restored from XML and created again. */
public final class PostgresFamilyOperatorAssertions {

	private static final String OPERATORS = "SELECT concat_ws('|', o.oprnamespace::regnamespace, o.oprname, "
			+ "o.oprleft::regtype, o.oprright::regtype, o.oprcode, o.oprcom::regoperator, o.oprnegate::regoperator, "
			+ "o.oprrest, o.oprjoin, o.oprcanhash, o.oprcanmerge) FROM pg_operator o "
			+ "WHERE o.oprnamespace::regnamespace::text IN ('app', '\"Odd s\"', 'public') ORDER BY 1";

	/** In the order of their dependencies. */
	private static final List<String> CLASS_SCHEMAS = List.of("Odd s", "shared", "app");

	private static final String CLASSES = "SELECT concat_ws('|', c.opcnamespace::regnamespace, c.opcname, am.amname, "
			+ "c.opcintype::regtype, c.opckeytype::regtype, c.opcdefault, f.opfnamespace::regnamespace, f.opfname) "
			+ "FROM pg_opclass c JOIN pg_am am ON am.oid = c.opcmethod JOIN pg_opfamily f ON f.oid = c.opcfamily "
			+ "WHERE c.opcnamespace::regnamespace::text IN ('app', '\"Odd s\"', 'shared') ORDER BY 1";

	private static final String FAMILIES = "SELECT concat_ws('|', f.opfnamespace::regnamespace, f.opfname, am.amname, "
			+ "obj_description(f.oid, 'pg_opfamily'), "
			+ "ARRAY(SELECT concat_ws(' ', a.amopstrategy, a.amopopr::regoperator, a.amoplefttype::regtype, "
			+ "a.amoprighttype::regtype, a.amoppurpose, (SELECT s.opfname FROM pg_opfamily s WHERE s.oid = a.amopsortfamily)) "
			+ "FROM pg_amop a WHERE a.amopfamily = f.oid ORDER BY 1), "
			+ "ARRAY(SELECT concat_ws(' ', p.amprocnum, p.amproc::regprocedure, p.amproclefttype::regtype, "
			+ "p.amprocrighttype::regtype) FROM pg_amproc p WHERE p.amprocfamily = f.oid ORDER BY 1)) "
			+ "FROM pg_opfamily f JOIN pg_am am ON am.oid = f.opfmethod "
			+ "WHERE f.opfnamespace::regnamespace::text IN ('app', '\"Odd s\"', 'shared') ORDER BY 1";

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
							+ "RIGHTARG = \"Odd s\".\"Mood\"[])",
					"CREATE OPERATOR app.=== (PROCEDURE = int8eq, LEFTARG = bigint, RIGHTARG = bigint)")) {
				statement.execute(sql);
			}
			int count = 7;
			if (connection.getMetaData().getDatabaseMajorVersion() < 14) {
				statement.execute("CREATE OPERATOR app.### (PROCEDURE = app.empty, LEFTARG = int[])");
				count++;
			}
			recreate(connection, statement, count);
			verifyOperatorAlter(connection, statement);
		}
	}

	/** Changes operators on the server and lets the differences undo and repeat the changes. */
	private static void verifyOperatorAlter(Connection connection, Statement statement) throws Exception {
		List<String> schemas = List.of("app", "Odd s");
		List<String> before = rows(statement, OPERATORS);
		Catalog original = read(connection, schemas);
		SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		SqlFactory<Catalog> alter = registry.getSqlFactory(original, SqlType.ALTER);
		Catalog changed = original.clone();
		for (String schema : schemas) {
			for (var operator : changed.getSchemas().get(schema).getOperators()) {
				switch (operator.getName()) {
				case "!==" -> operator.setRestrictFunctionName(null);
				case "<<<", ">>>" -> operator.setCommutativeOperatorName(null);
				case "===" -> {
					if ("int8eq".equals(operator.getFunctionName())) {
						operator.setJoinFunctionSchemaName("pg_catalog").setJoinFunctionName("eqjoinsel");
					} else {
						operator.setHashes(false);
					}
				}
				default -> {
				}
				}
			}
		}
		List<SqlOperation> operations = alter.createDiffSql(original.diff(changed));
		assertEquals(List.of(2L, 3L, 3L), counts(operations), operations.toString());
		execute(statement, operations);
		assertEquals(List.of(), alter.createDiffSql(read(connection, schemas).diff(changed)).stream()
				.map(SqlOperation::getSqlText).toList());

		operations = alter.createDiffSql(read(connection, schemas).diff(original));
		assertEquals(connection.getMetaData().getDatabaseMajorVersion() >= 17 ? List.of(5L, 0L, 0L)
				: List.of(2L, 3L, 3L), counts(operations), operations.toString());
		execute(statement, operations);
		assertEquals(before, rows(statement, OPERATORS));
	}

	private static List<Long> counts(List<SqlOperation> operations) {
		return List.of("ALTER", "DROP", "CREATE").stream().map(verb -> operations.stream()
				.filter(operation -> operation.getSqlText().startsWith(verb + " OPERATOR ")).count()).toList();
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
							+ "OPERATOR 15 <-> FOR ORDER BY pg_catalog.float_ops, OPERATOR 28 <@ (point, box), "
							+ "FUNCTION 1 gist_point_consistent(internal, point, smallint, oid, internal), "
							+ "FUNCTION 2 gist_box_union(internal, internal), FUNCTION 3 gist_point_compress(internal), "
							+ "FUNCTION 5 gist_box_penalty(internal, internal, internal), "
							+ "FUNCTION 6 gist_box_picksplit(internal, internal), "
							+ "FUNCTION 7 gist_box_same(box, box, internal), "
							+ "FUNCTION 8 gist_point_distance(internal, point, smallint, oid, internal), STORAGE box",
					"CREATE OPERATOR CLASS app.prefix_ops FOR TYPE text USING spgist AS OPERATOR 1 ~<~, "
							+ "FUNCTION 1 spg_text_config(internal, internal), FUNCTION 2 spg_text_choose(internal, internal), "
							+ "FUNCTION 3 spg_text_picksplit(internal, internal), "
							+ "FUNCTION 4 spg_text_inner_consistent(internal, internal), "
							+ "FUNCTION 5 spg_text_leaf_consistent(internal, internal)",
					"CREATE OPERATOR CLASS \"Odd s\".\"Mood ops\" DEFAULT FOR TYPE \"Odd s\".\"Mood\" USING hash AS "
							+ "OPERATOR 1 = (anyenum, anyenum), FUNCTION 1 hashenum(anyenum)")) {
				statement.execute(sql);
			}
			for (String sql : List.of("CREATE SCHEMA shared", "CREATE OPERATOR FAMILY shared.both USING btree",
					"COMMENT ON OPERATOR FAMILY shared.both USING btree IS 'int ''family'''",
					"CREATE OPERATOR CLASS shared.i4 FOR TYPE int4 USING btree FAMILY shared.both AS OPERATOR 1 <, "
							+ "OPERATOR 2 <=, OPERATOR 3 =, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 btint4cmp(int4, int4)",
					"CREATE OPERATOR CLASS shared.i8 FOR TYPE int8 USING btree FAMILY shared.both AS OPERATOR 1 <, "
							+ "OPERATOR 2 <=, OPERATOR 3 =, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 btint8cmp(int8, int8)",
					"ALTER OPERATOR FAMILY shared.both USING btree ADD OPERATOR 1 < (int4, int8), "
							+ "OPERATOR 3 = (int4, int8), FUNCTION 1 (int4, int8) btint48cmp(int4, int8)",
					"CREATE OPERATOR CLASS app.i2 FOR TYPE int2 USING btree FAMILY shared.both AS OPERATOR 1 <, "
							+ "OPERATOR 2 <=, OPERATOR 3 =, OPERATOR 4 >=, OPERATOR 5 >, FUNCTION 1 btint2cmp(int2, int2)",
					"CREATE OPERATOR FAMILY \"Odd s\".\"Empty family\" USING hash")) {
				statement.execute(sql);
			}
			List<String> classes = rows(statement, CLASSES);
			List<String> families = rows(statement, FAMILIES);
			assertEquals(8, classes.size(), classes.toString());
			assertEquals(7, families.size(), families.toString());
			Catalog full = SchemaUtils.readXml(new StringReader(read(connection, CLASS_SCHEMAS).asXml()));
			for (String name : List.of("i4", "i8")) {
				var operatorClass = full.getSchemas().get("shared").getOperatorClasses().get(name);
				assertEquals(5, operatorClass.getOperatorFamilies().size(), name);
				assertEquals(1, operatorClass.getFunctionFamilies().size(), name);
			}
			SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect(connection)
					.createSqlFactoryRegistry();
			registry.getOptions().setDecorateSchemaName(true);

			// a difference drops and creates every object in the order of its dependencies
			Catalog empty = full.clone();
			for (String name : CLASS_SCHEMAS) {
				Schema schema = empty.getSchemas().get(name);
				schema.getOperatorClasses().clear();
				schema.getOperators().clear();
				schema.getFunctions().clear();
				PostgresSchemaObjects.set(schema, List.of());
			}
			SqlFactory<Catalog> alter = registry.getSqlFactory(full, SqlType.ALTER);
			execute(statement, alter.createDiffSql(full.diff(empty)));
			assertEquals(List.of(), rows(statement, CLASSES));
			assertEquals(List.of(), rows(statement, FAMILIES));
			execute(statement, alter.createDiffSql(empty.diff(full)));
			assertEquals(classes, rows(statement, CLASSES));
			assertEquals(families, rows(statement, FAMILIES));
			Catalog reread = read(connection, CLASS_SCHEMAS);
			for (String name : CLASS_SCHEMAS) {
				Schema schema = reread.getSchemas().get(name);
				assertEquals(PostgresSchemaObjects.get(full.getSchemas().get(name)), PostgresSchemaObjects.get(schema));
				for (var operatorClass : full.getSchemas().get(name).getOperatorClasses()) {
					assertEquals(operatorClass.getSpecifics(),
							schema.getOperatorClasses().get(operatorClass.getName()).getSpecifics());
				}
			}

			verifyAlter(connection, statement, alter, reread, classes, families);

			// the schema CREATE
			for (String name : CLASS_SCHEMAS.reversed()) {
				statement.execute("DROP SCHEMA \"" + name + "\" CASCADE");
			}
			for (String name : CLASS_SCHEMAS) {
				Schema schema = full.getSchemas().get(name);
				SqlFactory<Schema> create = registry.getSqlFactory(schema, SqlType.CREATE);
				execute(statement, create.createSql(schema));
			}
			assertEquals(classes, rows(statement, CLASSES));
			assertEquals(families, rows(statement, FAMILIES));
		}
	}

	/** Changes classes on the server and lets the differences undo and repeat the changes. */
	private static void verifyAlter(Connection connection, Statement statement, SqlFactory<Catalog> alter,
			Catalog original, List<String> classes, List<String> families) throws SQLException {
		Catalog fewer = original.clone();
		Schema app = fewer.getSchemas().get("app");
		// one operator less; GiST keeps most members in the family on PostgreSQL 14 and later
		for (String name : List.of("int_ops", "point_ops", "array_ops")) {
			app.getOperatorClasses().get(name).getOperatorFamilies().remove(0);
		}
		fewer.getSchemas().get("Odd s").getOperatorClasses().get("Mood ops").setDefault(false);
		List<SqlOperation> operations = alter.createDiffSql(original.diff(fewer));
		assertEquals(4, operations.stream().filter(o -> o.getSqlText().startsWith("DO ")).count());
		execute(statement, operations);
		assertEquals(classes.stream().map(row -> row.contains("Mood ops") ? row.replace("|t|", "|f|") : row).toList(),
				rows(statement, CLASSES));
		Catalog actual = read(connection, CLASS_SCHEMAS);
		assertClasses(fewer, actual);

		// int_ops and point_ops only get a member with the input type, so the class stays
		operations = alter.createDiffSql(actual.diff(original));
		assertEquals(2, operations.stream().filter(o -> o.getSqlText().startsWith("ALTER OPERATOR FAMILY")).count(),
				operations.stream().map(SqlOperation::getSqlText).toList().toString());
		// YugabyteDB has btree indexes only on temporary tables
		statement.execute("CREATE TEMPORARY TABLE indexed (id int)");
		statement.execute("CREATE INDEX indexed_id ON indexed USING btree (id app.int_ops)");
		execute(statement, operations);
		statement.execute("DROP TABLE indexed");
		assertEquals(classes, rows(statement, CLASSES));
		assertEquals(families, rows(statement, FAMILIES));
		assertClasses(original, read(connection, CLASS_SCHEMAS));
	}

	private static void assertClasses(Catalog expected, Catalog actual) {
		for (String name : CLASS_SCHEMAS) {
			for (var operatorClass : expected.getSchemas().get(name).getOperatorClasses()) {
				var other = actual.getSchemas().get(name).getOperatorClasses().get(operatorClass.getName());
				assertEquals(operatorClass.getOperatorFamilies(), other.getOperatorFamilies(), operatorClass.getName());
				assertEquals(operatorClass.getFunctionFamilies(), other.getFunctionFamilies(), operatorClass.getName());
			}
		}
	}

	private static void execute(Statement statement, List<SqlOperation> operations) {
		for (SqlOperation operation : operations) {
			try {
				statement.execute(operation.getSqlText());
			} catch (SQLException e) {
				throw new AssertionError(operation.getSqlText() + "\nin\n"
						+ operations.stream().map(SqlOperation::getSqlText).toList(), e);
			}
		}
	}

	private static void recreate(Connection connection, Statement statement, int count) throws Exception {
		List<String> before = rows(statement, OPERATORS);
		assertEquals(count, before.size(), before.toString());
		Catalog catalog = SchemaUtils.readXml(new StringReader(read(connection, List.of("app", "Odd s")).asXml()));
		SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		for (SqlType type : List.of(SqlType.DROP, SqlType.CREATE)) {
			for (String schema : List.of("app", "Odd s")) {
				for (var operator : catalog.getSchemas().get(schema).getOperators()) {
					execute(statement, registry.createSql(operator, type));
				}
			}
			assertEquals(type == SqlType.DROP ? List.of() : before, rows(statement, OPERATORS));
		}
	}

	/**
	 * Only these schemas: the system schemas are large, and their overloaded functions
	 * can share a specific name.
	 */
	private static Catalog read(Connection connection, List<String> schemas) throws SQLException {
		var dialect = DialectResolver.getInstance().getDialect(connection);
		Catalog result = new Catalog(connection.getCatalog());
		result.setDialect(dialect);
		for (String schema : schemas) {
			var reader = dialect.getCatalogReader().getSchemaReader();
			reader.setSchemaName(schema);
			result.getSchemas().addAll(reader.getAllFull(connection));
		}
		assertEquals(schemas.size(), result.getSchemas().size());
		return result;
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
