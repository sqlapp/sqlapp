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

package dev.sqlapp.jdbc.sql.node;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.map;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlParser;

public class ReplaceVariableNodeFactoryTest {

	private static List<ReplaceVariableNode> parseNodes(final String sql) {
		return SqlParser.getInstance().parse(null, sql).getChildNodes().stream()
				.filter(ReplaceVariableNode.class::isInstance)
				.map(ReplaceVariableNode.class::cast)
				.toList();
	}

	@Test
	public void test1() {
		String sql = "  /*$aaa*/all_db_links  ";
		List<ReplaceVariableNode> list = parseNodes(sql);
		int i = 0;
		ReplaceVariableNode node = list.get(i++);
		Map<String, String> context = map();
		context.put("aaa", "dba");
		SqlParameterCollection sqlParameterCollection = new SqlParameterCollection();
		node.eval(context, sqlParameterCollection);
		assertEquals("dba", sqlParameterCollection.getSql());
	}

	@Test
	public void test2() {
		String sql = "  /*$aaa; length=3*/all_db_links  ";
		List<ReplaceVariableNode> list = parseNodes(sql);
		int i = 0;
		ReplaceVariableNode node = list.get(i++);
		Map<String, String> context = map();
		context.put("aaa", "dba");
		SqlParameterCollection sqlParameterCollection = new SqlParameterCollection();
		node.eval(context, sqlParameterCollection);
		assertEquals("dba_db_links", sqlParameterCollection.getSql());
	}

	@Test
	public void test3() {
		String sql = "  ORDER BY /*$_orderBy;sqlKeywordCheck=true*/aaa,bbb";
		List<ReplaceVariableNode> list = parseNodes(sql);
		int i = 0;
		ReplaceVariableNode node = list.get(i++);
		Map<String, String> context = map();
		context.put("_orderBy", "aa,bb");
		SqlParameterCollection sqlParameterCollection = new SqlParameterCollection();
		node.eval(context, sqlParameterCollection);
		assertEquals("aa,bb", sqlParameterCollection.getSql());
	}
}
