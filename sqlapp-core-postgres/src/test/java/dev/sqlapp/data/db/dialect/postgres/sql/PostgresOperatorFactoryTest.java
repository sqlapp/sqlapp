/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.FunctionFamily;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.OperatorClass;
import dev.sqlapp.data.schemas.OperatorFamily;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

class PostgresOperatorFactoryTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0, null);

	private Operator operator(String name) {
		Schema schema = new Schema("app");
		schema.setDialect(dialect);
		Operator operator = new Operator(name);
		schema.getOperators().add(operator);
		return operator;
	}

	private String sql(DbCommonObject<?> operator, SqlType type, boolean decorate) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(decorate);
		var operations = registry.createSql(operator, type);
		assertEquals(1, operations.size());
		return operations.get(0).getSqlText().replaceAll("\\s+", "");
	}

	@Test
	void binaryOperatorWithReferencesInOtherSchemas() {
		Operator operator = operator("===");
		operator.setFunctionSchemaName("Odd s").setFunctionName("Same");
		operator.setLeftArgument("int4");
		operator.setRightArgument("int4");
		operator.setCommutativeOperatorSchemaName("app").setCommutativeOperatorName("===");
		operator.setNegationOperatorSchemaName("Odd s").setNegationOperatorName("!==");
		operator.setHashes(true);
		operator.setMerges(true);
		assertEquals("CREATEOPERATORapp.===(PROCEDURE=\"Odds\".\"Same\",LEFTARG=INT,RIGHTARG=INT,"
				+ "COMMUTATOR=OPERATOR(app.===),NEGATOR=OPERATOR(\"Odds\".!==),HASHES,MERGES)",
				sql(operator, SqlType.CREATE, true));
		assertEquals("DROPOPERATORapp.===(INT,INT)", sql(operator, SqlType.DROP, true));
		assertEquals("CREATEOPERATOR===(PROCEDURE=\"Odds\".\"Same\",LEFTARG=INT,RIGHTARG=INT,COMMUTATOR====,"
				+ "NEGATOR=OPERATOR(\"Odds\".!==),HASHES,MERGES)", sql(operator, SqlType.CREATE, false));
	}

	@Test
	void prefixOperatorWithArrayArgument() {
		Operator operator = operator("!!!");
		operator.setFunctionName("is_empty");
		operator.setRightArgument("int4[]");
		assertEquals("CREATEOPERATORapp.!!!(PROCEDURE=app.is_empty,RIGHTARG=int4[])",
				sql(operator, SqlType.CREATE, true));
		assertEquals("DROPOPERATORapp.!!!(NONE,int4[])", sql(operator, SqlType.DROP, true));
	}

	@Test
	void operatorClassKeepsMembersTypesAndStorageThroughXml() throws Exception {
		Catalog catalog = new Catalog("db");
		catalog.setDialect(dialect);
		Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		OperatorClass operatorClass = new OperatorClass("ops");
		schema.getOperatorClasses().add(operatorClass);
		operatorClass.setDataTypeName("int4[]");
		operatorClass.setIndexType("gin");
		operatorClass.getSpecifics().put("STORAGE_TYPE", "int4");
		OperatorFamily contains = new OperatorFamily().setStrategyNumber(2);
		contains.setOperatorName("@>").setOperatorSchemaName("pg_catalog");
		contains.getSpecifics().put("MEMBER_TYPES", "anyarray, anyarray");
		operatorClass.getOperatorFamilies().add(contains);
		FunctionFamily compare = new FunctionFamily().setSupportNumber(1);
		compare.setFunctionSchemaName("Odd s").setFunctionName("Cmp(int4, int4)");
		operatorClass.getFunctionFamilies().add(compare);
		String expected = "CREATEOPERATORCLASSapp.opsFORTYPEint4[]USINGGINAS"
				+ "OPERATOR2pg_catalog.@>(anyarray,anyarray),FUNCTION1\"Odds\".\"Cmp\"(int4,int4),STORAGEint4";
		assertEquals(expected, sql(operatorClass, SqlType.CREATE, true));
		Catalog read = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		OperatorClass restored = read.getSchemas().get("app").getOperatorClasses().get("ops");
		assertEquals(expected, sql(restored, SqlType.CREATE, true));
		assertEquals("DROPOPERATORCLASSapp.opsUSINGGIN", sql(restored, SqlType.DROP, true));
	}

	@Test
	void operatorClassNamesItsFamilyAndSortFamily() {
		Schema schema = new Schema("app");
		schema.setDialect(dialect);
		OperatorClass operatorClass = new OperatorClass("ops");
		schema.getOperatorClasses().add(operatorClass);
		operatorClass.setDataTypeName("int4");
		operatorClass.setIndexType("gist");
		operatorClass.getSpecifics().put("OPERATOR_FAMILY", "My family");
		assertEquals("CREATEOPERATORCLASSapp.opsFORTYPEINTUSINGGISTFAMILYapp.\"Myfamily\"ASSTORAGEINT",
				sql(operatorClass, SqlType.CREATE, true));
		operatorClass.getSpecifics().put("OPERATOR_FAMILY_SCHEMA", "other");
		OperatorFamily distance = new OperatorFamily().setStrategyNumber(15);
		distance.setOperatorName("<->").setOperatorSchemaName("pg_catalog");
		distance.getSpecifics().put("SORT_FAMILY", "pg_catalog.float_ops");
		operatorClass.getOperatorFamilies().add(distance);
		assertEquals("CREATEOPERATORCLASSopsFORTYPEINTUSINGGISTFAMILYother.\"Myfamily\"AS"
				+ "OPERATOR15pg_catalog.<->FORORDERBYpg_catalog.float_ops", sql(operatorClass, SqlType.CREATE, false));
	}

	@Test
	void changedOperatorClassKeepsTheClassWhenMembersAreOnlyAdded() {
		Schema original = new Schema("app");
		original.setDialect(dialect);
		OperatorClass operatorClass = new OperatorClass("ops");
		original.getOperatorClasses().add(operatorClass);
		operatorClass.setDataTypeName("int4");
		operatorClass.setIndexType("btree");
		operatorClass.getOperatorFamilies().add(member(1, "<"));
		Schema more = original.clone();
		more.setDialect(dialect);
		more.getOperatorClasses().get("ops").getOperatorFamilies().add(member(3, "="));
		assertEquals(List.of("ALTER OPERATOR FAMILY app.ops USING BTREE ADD OPERATOR 3 pg_catalog.= (INT, INT)"),
				alter(original, more));
		assertEquals(List.of(), alter(original, original.clone()));

		List<String> replaced = alter(more, original);
		assertEquals(3, replaced.size(), replaced.toString());
		assertTrue(replaced.get(0).startsWith("DROP OPERATOR CLASS"), replaced.get(0));
		assertTrue(replaced.get(1).startsWith("DO '"), replaced.get(1));
		assertTrue(replaced.get(2).startsWith("CREATE OPERATOR CLASS"), replaced.get(2));
	}

	private static OperatorFamily member(int strategy, String operator) {
		OperatorFamily member = new OperatorFamily().setStrategyNumber(strategy);
		member.setOperatorName(operator).setOperatorSchemaName("pg_catalog");
		return member;
	}

	private Schema operators(Dialect dialect) {
		Schema schema = new Schema("app");
		schema.setDialect(dialect);
		for (String type : List.of("int4", "int8")) {
			Operator operator = new Operator("===");
			operator.setDialect(dialect);
			operator.setFunctionSchemaName("pg_catalog").setFunctionName(type + "eq");
			operator.setLeftArgument(type);
			operator.setRightArgument(type);
			schema.getOperators().add(operator);
		}
		return schema;
	}

	@Test
	void changedOperatorIsAlteredWhereTheVersionCan() {
		for (int version : new int[] { 9, 16, 18 }) {
			Dialect dialect = DialectResolver.getInstance().getDialect("postgres", version, 0, null);
			Schema original = operators(dialect);
			assertEquals(List.of(), alter(dialect, original, operators(dialect)));

			// only the overload with the changed value
			Schema estimator = operators(dialect);
			estimator.getOperators().get(1).setRestrictFunctionSchemaName("pg_catalog").setRestrictFunctionName("eqsel");
			List<String> sql = alter(dialect, original, estimator);
			if (version == 9) {
				assertEquals(List.of("DROP OPERATOR app.=== (BIGINT, BIGINT)", "CREATE OPERATOR app.==="), heads(sql));
			} else {
				assertEquals(List.of("ALTER OPERATOR app.=== (BIGINT, BIGINT) SET (RESTRICT = pg_catalog.eqsel)"), sql);
				assertEquals(List.of("ALTER OPERATOR app.=== (BIGINT, BIGINT) SET (RESTRICT = NONE)"),
						alter(dialect, estimator, original));
			}

			Schema linked = operators(dialect);
			linked.getOperators().get(0).setCommutativeOperatorName("===").setHashes(true);
			sql = alter(dialect, original, linked);
			if (version == 18) {
				assertEquals(List.of("ALTER OPERATOR app.=== (INT, INT) SET (COMMUTATOR = OPERATOR(app.===), HASHES)"),
						sql);
			} else {
				assertEquals(List.of("DROP OPERATOR app.=== (INT, INT)", "CREATE OPERATOR app.==="), heads(sql));
			}
			// no version can remove them
			assertEquals(List.of("DROP OPERATOR app.=== (INT, INT)", "CREATE OPERATOR app.==="),
					heads(alter(dialect, linked, original)));
		}
	}

	@Test
	void newCommutatorIsCreatedBeforeTheOperatorThatNamesIt() {
		Schema original = operators(dialect);
		Schema target = operators(dialect);
		Operator commutator = new Operator("~==");
		target.getOperators().add(commutator);
		commutator.setFunctionSchemaName("pg_catalog").setFunctionName("int4eq");
		commutator.setLeftArgument("int4");
		commutator.setRightArgument("int4");
		commutator.setCommutativeOperatorName("===");
		target.getOperators().get(0).setCommutativeOperatorName("~==");
		assertEquals(List.of("CREATE OPERATOR app.~==",
				"ALTER OPERATOR app.=== (INT, INT) SET (COMMUTATOR = OPERATOR(app.~==))"),
				heads(alter(original, target)));
	}

	/** Without the multiline body of CREATE. */
	private static List<String> heads(List<String> sql) {
		return sql.stream().map(text -> text.startsWith("CREATE") ? text.replaceFirst("(?s) \\(.*", "") : text).toList();
	}

	private List<String> alter(Schema original, Schema target) {
		return alter(dialect, original, target);
	}

	private static List<String> alter(Dialect dialect, Schema original, Schema target) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		SqlFactory<Schema> factory = registry.getSqlFactory(original, SqlType.ALTER);
		return factory.createDiffSql(original.diff(target)).stream().map(o -> o.getSqlText().strip()).toList();
	}
}
