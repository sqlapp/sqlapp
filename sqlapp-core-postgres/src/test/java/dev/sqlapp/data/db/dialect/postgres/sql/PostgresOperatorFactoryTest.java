/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.Schema;

class PostgresOperatorFactoryTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0, null);

	private Operator operator(String name) {
		Schema schema = new Schema("app");
		schema.setDialect(dialect);
		Operator operator = new Operator(name);
		schema.getOperators().add(operator);
		return operator;
	}

	private String sql(Operator operator, SqlType type, boolean decorate) {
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
}
