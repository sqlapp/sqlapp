/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.StringReader;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DefaultDialectHolder;
import dev.sqlapp.data.db.dialect.Dialect;

public class OperatorTest extends AbstractDbObjectTest<Operator> {

	private static final Dialect dialect = DefaultDialectHolder.DefaultDialect;

	public static Operator getOperator(String dbTypeName) {
		Operator operator = new Operator();
		operator.setDialect(dialect);
		operator.setFunctionName("funcA");
		operator.setLeftArgument(new OperatorArgument("BOX"));
		operator.setRightArgument(new OperatorArgument("BOX2"));
		operator.setHashes(true);
		operator.setMerges(true);
		operator.getBindings().add(OperatorBindingTest.getOperatorBinding("VARCHAR"));
		return operator;
	}

	public static OperatorArgument getArgument(String dbTypeName) {
		OperatorArgument argument = new OperatorArgument();
		argument.setDataTypeName(dbTypeName);
		return argument;
	}

	@Override
	protected Operator getObject() {
		return getOperator("varchar");
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<Operator> getHandler() {
		return getObject().getDbObjectXmlReaderHandler();
	}

	@Override
	protected void testDiffString(Operator obj1, Operator obj2) {
		obj2.setFunctionName("funcB");
		obj2.setHashes(false);
		obj2.getLeftArgument().setDataTypeName("int");
		DbObjectDifference diff = obj1.diff(obj2);
		this.testDiffString(diff);
	}

	@Test
	public void test1() throws XMLStreamException {
		Operator operator = new Operator("===");
		operator.setDialect(dialect);
		operator.setLeftArgument(new OperatorArgument("BOX"));
		assertEquals("===(BOX,)", operator.getSpecificName());
		operator.setRightArgument(new OperatorArgument("BOX2"));
		assertEquals("===(BOX,BOX2)", operator.getSpecificName());
	}

	@Test
	public void test2() throws XMLStreamException {
		Operator operator = new Operator("contains");
		operator.setDialect(dialect);
		assertEquals("contains", operator.getSpecificName());
	}

	@Test
	public void referencesInOtherSchemasSurviveXml() throws Exception {
		Catalog catalog = new Catalog("db");
		Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		Operator operator = new Operator("===");
		schema.getOperators().add(operator);
		operator.setFunctionName("func").setFunctionSchemaName("s1");
		operator.setCommutativeOperatorName("=~").setCommutativeOperatorSchemaName("s2");
		operator.setNegationOperatorName("!~").setNegationOperatorSchemaName("s3");
		operator.setRestrictFunctionName("eqsel").setRestrictFunctionSchemaName("s4");
		operator.setJoinFunctionName("eqjoinsel").setJoinFunctionSchemaName("s5");
		assertReferences(operator);
		Catalog read = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertReferences(read.getSchemas().get("app").getOperators().get(0));
	}

	@Test
	public void schemaNamesMayBeSetBeforeTheNames() {
		Operator operator = new Operator("===");
		operator.setFunctionSchemaName("s1").setFunctionName("func");
		operator.setCommutativeOperatorSchemaName("s2").setCommutativeOperatorName("=~");
		operator.setNegationOperatorSchemaName("s3").setNegationOperatorName("!~");
		operator.setRestrictFunctionSchemaName("s4").setRestrictFunctionName("eqsel");
		operator.setJoinFunctionSchemaName("s5").setJoinFunctionName("eqjoinsel");
		assertReferences(operator);
		operator.setCommutativeOperatorName(null).setNegationOperatorName(null);
		operator.setRestrictFunctionName(null).setJoinFunctionName(null);
		assertNull(operator.getCommutativeOperatorName());
		assertNull(operator.getNegationOperatorName());
		assertNull(operator.getRestrictFunctionName());
		assertNull(operator.getJoinFunctionName());
	}

	@Test
	public void prefixOperatorHasOnlyARightArgument() throws Exception {
		Catalog catalog = new Catalog("db");
		Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		Operator operator = new Operator("!!!");
		schema.getOperators().add(operator);
		operator.setRightArgument(new OperatorArgument("int4[]"));
		assertPrefix(operator);
		Catalog read = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertPrefix(read.getSchemas().get("app").getOperators().get(0));
	}

	@Test
	public void overloadsOfKnownTypesStayApart() throws Exception {
		Catalog catalog = new Catalog("db");
		catalog.setDialect(dialect);
		Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		for (String type : new String[] { "int", "bigint" }) {
			Operator operator = new Operator("===");
			operator.setDialect(dialect);
			operator.setId(type);
			operator.setLeftArgument(type);
			operator.setRightArgument(type);
			schema.getOperators().add(operator);
		}
		assertOverloads(catalog);
		assertOverloads(catalog.clone());
		assertOverloads(SchemaUtils.readXml(new StringReader(catalog.asXml())));
	}

	private static void assertOverloads(Catalog catalog) {
		OperatorCollection operators = catalog.getSchemas().get("app").getOperators();
		assertEquals("[===(INT,INT), ===(BIGINT,BIGINT)]",
				operators.stream().map(Operator::getSpecificName).toList().toString());
		for (Operator operator : operators) {
			assertSame(operator, operators.get(operator.getSpecificName()));
		}
	}

	private static void assertPrefix(Operator operator) {
		assertNull(operator.getLeftArgument());
		assertEquals("int4[]", operator.getRightArgument().getDataTypeName());
		assertSame(operator, operator.getRightArgument().getParent());
	}

	private static void assertReferences(Operator operator) {
		assertEquals("s1.func", operator.getFunctionSchemaName() + "." + operator.getFunctionName());
		assertEquals("s2.=~", operator.getCommutativeOperatorSchemaName() + "." + operator.getCommutativeOperatorName());
		assertEquals("s3.!~", operator.getNegationOperatorSchemaName() + "." + operator.getNegationOperatorName());
		assertEquals("s4.eqsel", operator.getRestrictFunctionSchemaName() + "." + operator.getRestrictFunctionName());
		assertEquals("s5.eqjoinsel", operator.getJoinFunctionSchemaName() + "." + operator.getJoinFunctionName());
	}
}
