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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * カラムと比較条件のバインド変数のノードのファクトリ
 * 
 * @author satoh
 *
 */
public abstract class AbstractColumnNodeFactory<T extends AbstractColumnNode> extends AbstractCommentNodeFactory<T> {

	protected static final String OPEREATOR_PATTERN = "((?<column>[^%{}\\s\\n=><^!]+)[\\s\n]*(?<operator>in|>=|<=|<>|>|<|=|like|REGEXP|^=|!=)){0,1}";

	private static final String[] OPERATORS = { "in", ">=", "<=", "<>", ">", "<", "=", "like", "REGEXP", "!=" };

	/**
	 * A bind comment. Comments starting with {@code +} (hints), {@code *},
	 * {@code #}, {@code $} or {@code %} (directives such as the count marker of
	 * {@code CountSqlConverter}) are never bind comments.
	 */
	private static final String EXPRESSION_PATTERN = "/\\*(?<expression>[^+*#$%\\s][\\S]*?)\\*/";

	/**
	 * The bind comment and sample value of each match pattern, without the column.
	 */
	private final Map<Pattern, Pattern> valuePatterns = new IdentityHashMap<>();

	/**
	 * Creates a pattern of an optional column and operator, a bind comment and this
	 * sample value.
	 */
	protected Pattern columnPattern(String sampleValue) {
		final String value = EXPRESSION_PATTERN + sampleValue;
		final Pattern pattern = Pattern.compile(OPEREATOR_PATTERN + "(?<value>\\s*?" + value + ")",
				Pattern.CASE_INSENSITIVE);
		valuePatterns.put(pattern, Pattern.compile(value, Pattern.CASE_INSENSITIVE));
		return pattern;
	}

	/**
	 * Searches from the places where a match can start. Trying the column at every
	 * character takes time quadratic in the longest text without whitespace, such
	 * as a select list. A match always contains a bind comment, so its earliest
	 * start is found by walking back from each comment. The pattern itself still
	 * decides the match.
	 */
	@Override
	protected MatchFinder matchFinder(Pattern pattern, String sql) {
		final Pattern valuePattern = valuePatterns.get(pattern);
		if (valuePattern == null) {
			return super.matchFinder(pattern, sql);
		}
		final List<int[]> starts = matchStarts(valuePattern, sql);
		return new MatchFinder() {
			private int from = 0;

			@Override
			public boolean find(Matcher matcher) {
				int start = Integer.MAX_VALUE;
				for (int[] range : starts) {
					if (range[1] >= from) {
						start = Math.min(start, Math.max(from, range[0]));
					}
				}
				if (start == Integer.MAX_VALUE || !matcher.find(start)) {
					return false;
				}
				from = matcher.end();
				return true;
			}
		};
	}

	/** Returns the inclusive ranges of positions where a match can start. */
	private static List<int[]> matchStarts(Pattern valuePattern, String sql) {
		final List<int[]> result = new ArrayList<>();
		final Matcher value = valuePattern.matcher(sql);
		for (int comment = sql.indexOf("/*"); comment >= 0; comment = sql.indexOf("/*", comment + 1)) {
			if (!value.region(comment, sql.length()).lookingAt()) {
				continue;
			}
			final int operatorEnd = skipSpacesBack(sql, comment);
			result.add(new int[] { operatorEnd, comment });
			for (String operator : OPERATORS) {
				final int operatorStart = operatorEnd - operator.length();
				if (!sql.regionMatches(true, operatorStart, operator, 0, operator.length())) {
					continue;
				}
				final int columnEnd = skipSpacesBack(sql, operatorStart);
				int columnStart = columnEnd;
				while (columnStart > 0 && isColumnCharacter(sql.charAt(columnStart - 1))) {
					columnStart--;
				}
				if (columnStart < columnEnd) {
					result.add(new int[] { columnStart, columnEnd - 1 });
				}
			}
		}
		return result;
	}

	private static int skipSpacesBack(String sql, int end) {
		int position = end;
		while (position > 0 && isSpace(sql.charAt(position - 1))) {
			position--;
		}
		return position;
	}

	/** The characters of <code>\\s</code> in a pattern. */
	private static boolean isSpace(char c) {
		return c == ' ' || c >= '\t' && c <= '\r';
	}

	/** The characters of the column group in {@link #OPEREATOR_PATTERN}. */
	private static boolean isColumnCharacter(char c) {
		return !isSpace(c) && "%{}=><^!".indexOf(c) < 0;
	}

	@Override
	protected void setNodeValue(T node, Matcher matcher) {
		super.setNodeValue(node, matcher);
		node.setOperator(matcher.group("operator"));
		node.setColumn(matcher.group("column"));
		node.setMatchText(matcher.group(0));
	}
}
