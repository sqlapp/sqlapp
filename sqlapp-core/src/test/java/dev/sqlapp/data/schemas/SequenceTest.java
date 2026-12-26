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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

public class SequenceTest extends AbstractDbObjectTest<Sequence> {

	public static Sequence getSequence(String name) {
		Sequence sequence = new Sequence(name);
		sequence.setIncrementBy(2);
		sequence.setNextValue(999999);
		sequence.setStartValue(1);
		sequence.setMaxValue(88888);
		sequence.setMinValue(3);
		sequence.setCacheSize(10);
		sequence.setCycle(true);
		return sequence;
	}

	@Override
	protected Sequence getObject() {
		return getSequence("SequenceA");
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<Sequence> getHandler() {
		return this.getObject().getDbObjectXmlReaderHandler();
	}

	@Test
	public void testSequence() {
		Sequence sequence = new Sequence("TEST");
		sequence.setDataType(DataType.TINYINT);
		sequence.setIncrementBy(1);
		sequence.setMinValue(Short.MIN_VALUE);
		assertEquals(BigInteger.valueOf(Byte.MIN_VALUE), sequence.getMinValue());
		//
		sequence.setMaxValue(Short.MAX_VALUE);
		assertEquals(BigInteger.valueOf(Byte.MAX_VALUE), sequence.getMaxValue());
	}

	@Override
	protected void testDiffString(Sequence obj1, Sequence obj2) {
		obj2.setIncrementBy(3);
		obj2.setNextValue(9);
		obj2.setStartValue(9);
		obj2.setMaxValue(8);
		obj2.setMinValue(4);
		obj2.setCacheSize(11);
		obj2.setCycle(false);
		DbObjectDifference diff = obj1.diff(obj2);
		this.testDiffString(diff);
	}

	@Test
	void cacheSizeAloneKeepsDefaultNoCacheAndSizeThroughXml() throws Exception {
		for (Integer size : new Integer[] { null, 0, 1, 20 }) {
			Sequence sequence = new Sequence("S").setCacheSize(size);
			String xml = sequence.asXml();
			assertFalse(xml.contains(" cache="), xml);
			Sequence restored = SchemaUtils.readXml(new java.io.StringReader(xml));
			assertEquals(size, restored.getCacheSize());
			assertTrue(sequence.equals(restored));
		}
		assertFalse(new Sequence("S").equals(new Sequence("S").setCacheSize(0)));
	}

	@Test
	void oldLastValueAttributesLoadAsTheNextValueAndAreNotWritten() throws Exception {
		Sequence sequence = SchemaUtils.readXml(new java.io.StringReader("<sequence name=\"S\" lastValue=\"42\"/>"));
		assertEquals(BigInteger.valueOf(42), sequence.getNextValue());
		assertTrue(sequence.asXml().contains(" nextValue=\"42\""), sequence.asXml());
		assertFalse(sequence.asXml().contains("lastValue"), sequence.asXml());
		for (String attributes : new String[] { "lastValue=\"1\" nextValue=\"42\"", "nextValue=\"42\" lastValue=\"1\"" }) {
			sequence = SchemaUtils.readXml(new java.io.StringReader("<sequence name=\"S\" " + attributes + "/>"));
			assertEquals(BigInteger.valueOf(42), sequence.getNextValue());
		}
		Column column = SchemaUtils.readXml(new java.io.StringReader(
				"<column name=\"ID\" dataType=\"BIGINT\" identity=\"true\" identityLastValue=\"7\"/>"));
		assertEquals(7L, column.getIdentityNextValue());
		assertTrue(column.asXml().contains(" identityNextValue=\"7\""), column.asXml());
		assertFalse(column.asXml().contains("identityLastValue"), column.asXml());
	}

	@Test
	void removedCacheFlagFailsUnlessItStatesTheDefault() throws Exception {
		Sequence legacy = SchemaUtils.readXml(new java.io.StringReader("<sequence name=\"S\" cache=\"true\"/>"));
		assertNull(legacy.getCacheSize());
		for (String value : new String[] { "false", "x" }) {
			var e = assertThrows(Exception.class, () -> SchemaUtils.readXml(
					new java.io.StringReader("<sequence name=\"S\" cache=\"" + value + "\" cacheSize=\"20\"/>")));
			assertTrue(String.valueOf(IdentityColumnOptionsTest.rootCause(e).getMessage()).contains("cacheSize=\"0\""),
					e::toString);
		}
	}

	@Test
	void unsignedBigintRetains64BitRangeThroughTypeAssignmentAndXml() throws Exception {
		BigInteger maximum = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
		for (boolean typeFirst : new boolean[] { true, false }) {
			Sequence sequence = new Sequence("unsigned_range");
			if (typeFirst)
				sequence.setDataType(DataType.UBIGINT);
			sequence.setMaxValue(maximum.subtract(BigInteger.ONE));
			if (!typeFirst)
				sequence.setDataType(DataType.UBIGINT);
			assertEquals(maximum.subtract(BigInteger.ONE), sequence.getMaxValue());
			Sequence restored = SchemaUtils.readXml(new java.io.StringReader(sequence.asXml()));
			assertEquals(maximum.subtract(BigInteger.ONE), restored.getMaxValue());
			sequence.setMaxValue(maximum.add(BigInteger.ONE));
			assertEquals(maximum, sequence.getMaxValue());
			sequence.setMinValue(BigInteger.valueOf(-1));
			assertEquals(BigInteger.ZERO, sequence.getMinValue());
		}
	}
}
