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

/**
 * 
 */
package dev.sqlapp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * @author satoh
 *
 */
public class StringUtilsTest {

	/**
	 * Test method for
	 * {@link dev.sqlapp.util.StringUtils#camelToSnake(java.lang.String)}.
	 */
	@Test
	public void camelToSnake() {
		assertEquals("AAAA_BBBB_CCCC", StringUtils.camelToSnake("aaaaBbbbCccc"));
		assertEquals("AAAA_CCCC", StringUtils.camelToSnake("aaaaCccc"));
	}

	/**
	 * Test method for
	 * {@link dev.sqlapp.util.StringUtils#snakeToPascal(java.lang.String)}.
	 */
	@Test
	public void testUnderscoreToPascal() {
		assertEquals("AaaaBbbbCccc", StringUtils.snakeToPascal("AAAA_BBBB_CCCC"));
		assertEquals("AaaaCccc", StringUtils.snakeToPascal("AAAA__CCCC"));
	}

	/**
	 * Test method for
	 * {@link dev.sqlapp.util.StringUtils#camelToSnake(java.lang.String)}.
	 */
	@Test
	public void testCamelToSnake() {
		assertEquals("AAAA_BBBB_CCCC", StringUtils.camelToSnake("aaaaBbbbCccc"));
	}

	/**
	 * Test method for
	 * {@link dev.sqlapp.util.StringUtils#containsUpperCase(java.lang.String)}.
	 */
	@Test
	public void testContainsUpperCase() {
		assertTrue(StringUtils.containsUpperCase("AaaaBbbb"));
		assertTrue(StringUtils.containsUpperCase("AAABBB"));
		assertFalse(StringUtils.containsUpperCase("aaabbbb"));
	}

	/**
	 * Test method for
	 * {@link dev.sqlapp.util.StringUtils#containsUpperCase(java.lang.String)}.
	 */
	@Test
	public void testContainsLowerCase() {
		assertTrue(StringUtils.containsLowerCase("AaaaBbbb"));
		assertFalse(StringUtils.containsLowerCase("AAABBB"));
		assertTrue(StringUtils.containsLowerCase("aaabbbb"));
	}

	@Test
	public void testCapitalize() {
		assertEquals("AaaaBbbb", StringUtils.capitalize("aaaaBbbb"));
		assertEquals("aaaaBbbb", StringUtils.uncapitalize("AaaaBbbb"));
	}

	@Test
	public void testTransposition() {
		assertEquals("a\na\na", StringUtils.transposition("aaa", " "));
		assertEquals("aB\nab\nab\n b", StringUtils.transposition("aaa\nBbbb", " "));
	}

	@Test
	public void transpositionKeepsSupplementaryCharacters() {
		final String kanji = "\uD842\uDFB7";
		final String key = "\uD83D\uDD11";
		assertEquals(kanji + "x\na" + key + "\nb ", StringUtils.transposition(kanji + "ab\nx" + key, " "));
	}

	@Test
	public void displayWidthCountsSupplementaryCharactersOnce() {
		final String kanji = "\uD842\uDFB7";
		for (final String[] value : new String[][] { { "", "0" }, { "ab", "2" }, { "\u8868a", "3" }, { kanji, "2" },
				{ kanji + "ab", "4" }, { "a" + kanji + "b" + kanji + "c", "7" } }) {
			assertEquals(Integer.parseInt(value[1]), StringUtils.getDisplayWidth(value[0]), value[0]);
			assertEquals(Integer.parseInt(value[1]), StringUtils.getDisplayWidth(new StringBuilder(value[0])), value[0]);
		}
		assertEquals(0, StringUtils.getDisplayWidth((String) null));
		assertEquals(0, StringUtils.getDisplayWidth((StringBuilder) null));
	}
}
