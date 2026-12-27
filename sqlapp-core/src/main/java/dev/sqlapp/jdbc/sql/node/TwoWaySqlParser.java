/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
import dev.sqlapp.data.db.sql.RowComparisonOperator;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.FetchDirection;
import dev.sqlapp.jdbc.sql.GeneratedKey;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.ResultSetConcurrency;
import dev.sqlapp.jdbc.sql.ResultSetHoldability;
import dev.sqlapp.jdbc.sql.ResultSetType;
import dev.sqlapp.jdbc.sql.SqlLexicalSettings;
import dev.sqlapp.jdbc.sql.SqlScanner;
import dev.sqlapp.jdbc.sql.SqlScanner.Kind;
import dev.sqlapp.jdbc.sql.SqlScanner.TokenBuffer;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

/**
 * Single-pass linear 2-way SQL template parser built on {@link SqlScanner}.
 */
public final class TwoWaySqlParser {

	private static final ConcurrentHashMap<Class<? extends Dialect>, List<String>> DEFAULT_LITERALS_CACHE = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<String, Boolean> VALID_MVEL_CACHE = new ConcurrentHashMap<>();

	private TwoWaySqlParser() {
	}

	/** Parses {@code sql} into an immutable-structure {@link SqlNode} tree. */
	public static SqlNode parse(final Dialect dialect, final SqlType sqlType, final String sql) {
		final SqlNode root = new SqlNode(dialect, sqlType);
		if (sql == null || sql.isEmpty()) {
			root.setSourceSql(sql == null ? "" : sql);
			return root;
		}
		root.setSourceSql(sql);
		// Fast path: SQL with neither block comments nor -- line comments has no directives.
		if (sql.indexOf("/*") < 0 && sql.indexOf("--") < 0) {
			final SqlPartNode part = new SqlPartNode();
			part.setSql(sql);
			part.setSourceSql(sql);
			part.setIndex(0);
			root.addChildNode(part);
			return root;
		}
		final SqlLexicalSettings settings = dialect != null
				? dialect.getSqlLexicalSettings()
				: SqlLexicalSettings.standard();
		final List<String> dialectDefaultLiterals = getDialectDefaultLiterals(dialect);
		final TokenBuffer tokens = SqlScanner.scan(sql, settings);
		final ParserState state = new ParserState(sql, settings, dialectDefaultLiterals, tokens, root);
		state.parseAll();
		root.setParameters(collectParameters(root));
		return root;
	}

	private static List<String> getDialectDefaultLiterals(final Dialect dialect) {
		if (dialect == null) {
			return List.of();
		}
		return DEFAULT_LITERALS_CACHE.computeIfAbsent(dialect.getClass(), cls -> {
			final Set<String> unique = new HashSet<>();
			for (final DataType dataType : DataType.values()) {
				final DbDataType<?> dt = dialect.getDbDataTypes().getDbTypeStrict(dataType);
				if (dt == null) {
					continue;
				}
				final String lit = dt.getDefaultValueLiteral();
				if (lit != null) {
					final String trimmed = lit.trim();
					if (!trimmed.isEmpty() && isDialectDefaultCandidate(trimmed)) {
						unique.add(trimmed);
					}
				}
			}
			final List<String> list = new ArrayList<>(unique);
			list.sort(Comparator.comparingInt(String::length).reversed());
			return List.copyOf(list);
		});
	}

	private static boolean isDialectDefaultCandidate(final String lit) {
		final char first = lit.charAt(0);
		if (first == '\'' || first == '+' || first == '-' || (first >= '0' && first <= '9')) {
			return false;
		}
		final String upper = lit.toUpperCase(Locale.ROOT);
		return !upper.equals("TRUE") && !upper.equals("FALSE") && !upper.equals("NULL")
				&& !upper.equals("DEFAULT") && !upper.equals("CURRENT_DATE")
				&& !upper.equals("CURRENT_TIME") && !upper.equals("CURRENT_TIMESTAMP")
				&& !upper.equals("LOCALTIME") && !upper.equals("LOCALTIMESTAMP");
	}

	private static final class BlockFrame {
		final NeedsEndNode block;
		final int openerOffset;
		Node activeBranch;
		int staticStart = -1;
		int staticEnd = -1;

		BlockFrame(final NeedsEndNode block, final int openerOffset) {
			this.block = block;
			this.openerOffset = openerOffset;
			this.activeBranch = block;
		}
	}

	private static final class ParserState {
		private final String sql;
		private final SqlLexicalSettings settings;
		private final List<String> dialectDefaultLiterals;
		private TokenBuffer tokens;
		private final SqlNode root;
		private final Deque<BlockFrame> stack = new ArrayDeque<>();
		private int rootStaticStart = -1;
		private int rootStaticEnd = -1;
		/** Lower bound of token index for the current pending static span (for column/operator lookback). */
		private int staticTokenFloor = 0;
		private boolean inLineElse = false;

		ParserState(final String sql, final SqlLexicalSettings settings, final List<String> dialectDefaultLiterals,
				final TokenBuffer tokens, final SqlNode root) {
			this.sql = sql;
			this.settings = settings;
			this.dialectDefaultLiterals = dialectDefaultLiterals;
			this.tokens = tokens;
			this.root = root;
		}

		void parseAll() {
			parseCurrentTokens();
			flushStatic();
			if (!stack.isEmpty()) {
				final BlockFrame unclosed = stack.peek();
				throw parseError("Unclosed block directive: " + unclosed.block.getMatchText(),
						sql.length(), unclosed.openerOffset);
			}
		}

		private void parseCurrentTokens() {
			final int count = tokens.size();
			int i = 0;
			while (i < count) {
				final Kind kind = tokens.kind(i);
				if (kind == Kind.BLOCK_COMMENT) {
					i = handleBlockComment(i);
				} else if (kind == Kind.LINE_COMMENT) {
					i = handleLineComment(i);
				} else {
					if (tokens.isUnterminated(i)) {
						final String what = kind == Kind.STRING_LITERAL ? "string literal" : "quoted identifier";
						throw parseError("Unterminated " + what, tokens.start(i), -1);
					}
					appendStatic(tokens.start(i), tokens.end(i));
					i++;
				}
			}
		}

		private Node currentContainer() {
			return stack.isEmpty() ? root : stack.peek().activeBranch;
		}

		private int currentNestedLevel() {
			return stack.size();
		}

		private void appendStatic(final int start, final int end) {
			if (start >= end) {
				return;
			}
			if (stack.isEmpty()) {
				if (rootStaticStart < 0) {
					rootStaticStart = start;
				}
				rootStaticEnd = end;
			} else {
				final BlockFrame frame = stack.peek();
				if (frame.staticStart < 0) {
					frame.staticStart = start;
				}
				frame.staticEnd = end;
			}
		}

		private int currentStaticStart() {
			return stack.isEmpty() ? rootStaticStart : stack.peek().staticStart;
		}

		private int currentStaticEnd() {
			return stack.isEmpty() ? rootStaticEnd : stack.peek().staticEnd;
		}

		private void setCurrentStaticRange(final int start, final int end) {
			if (stack.isEmpty()) {
				rootStaticStart = start;
				rootStaticEnd = end;
			} else {
				final BlockFrame frame = stack.peek();
				frame.staticStart = start;
				frame.staticEnd = end;
			}
		}

		private void flushStatic() {
			final int start = currentStaticStart();
			final int end = currentStaticEnd();
			if (start >= 0 && end > start) {
				final SqlPartNode part = new SqlPartNode();
				part.setIndex(start);
				part.setSourceSql(sql);
				part.setSql(sql.substring(start, end));
				part.setNestedLevel(currentNestedLevel());
				currentContainer().addChildNode(part);
			}
			setCurrentStaticRange(-1, -1);
		}

		private void addDirectiveNode(final Node node, final int nextTokenFloor) {
			flushStatic();
			node.setSourceSql(sql);
			node.setNestedLevel(currentNestedLevel());
			currentContainer().addChildNode(node);
			staticTokenFloor = nextTokenFloor;
		}

		private int handleLineComment(final int index) {
			final int start = tokens.start(index);
			final int end = tokens.end(index);
			// Line branches only apply to "-- ..." at the start of a line inside an open IfNode.
			if (stack.isEmpty() || !(stack.peek().block instanceof IfNode ifNode)) {
				appendStatic(start, end);
				return index + 1;
			}
			if (end - start < 2 || sql.charAt(start) != '-' || sql.charAt(start + 1) != '-') {
				appendStatic(start, end);
				return index + 1;
			}
			if (!isAtLineStart(start)) {
				appendStatic(start, end);
				return index + 1;
			}
			int p = skipHorizontalSpaces(start + 2, end);
			if (matchesKeywordAt(p, end, "ELSEIF")) {
				throw parseError("Use '-- else if' instead of '-- elseif'", start, stack.peek().openerOffset);
			}
			if (!matchesKeywordAt(p, end, "ELSE")) {
				appendStatic(start, end);
				return index + 1;
			}
			final int afterElse = p + 4;
			final int afterElseWs = skipHorizontalSpaces(afterElse, end);
			if (afterElseWs > afterElse && matchesKeywordAt(afterElseWs, end, "IF")) {
				// -- else if <condition>
				if (ifNode.getElseNode() != null) {
					throw parseError("else if cannot follow else", start, stack.peek().openerOffset);
				}
				final int condStart = skipHorizontalSpaces(afterElseWs + 2, end);
				final String condition = sql.substring(condStart, end).trim();
				if (condition.isEmpty()) {
					throw parseError("Empty condition in '-- else if'", start, stack.peek().openerOffset);
				}
				validateMvelExpression(condition, condStart);
				trimTrailingHorizontalSpacesOfCurrentLine(start);
				flushStatic();
				final ElseIfNode branch = new ElseIfNode();
				branch.setIndex(start);
				branch.setSourceSql(sql);
				branch.setMatchText(sql.substring(start, end));
				branch.setSql(branch.getMatchText());
				branch.setExpression(condition);
				branch.setNestedLevel(currentNestedLevel());
				branch.setParent(ifNode);
				ifNode.getElseIfNodes().add(branch);
				stack.peek().activeBranch = branch;
				staticTokenFloor = index + 1;
				return index + 1;
			}
			// -- else [inline SQL]
			if (ifNode.getElseNode() != null) {
				throw parseError("Duplicate else branch", start, stack.peek().openerOffset);
			}
			trimTrailingHorizontalSpacesOfCurrentLine(start);
			flushStatic();
			final ElseNode branch = new ElseNode();
			branch.setIndex(start);
			branch.setSourceSql(sql);
			branch.setMatchText(sql.substring(start, afterElse));
			branch.setSql(branch.getMatchText());
			branch.setNestedLevel(currentNestedLevel());
			ifNode.setElseNode(branch);
			stack.peek().activeBranch = branch;
			staticTokenFloor = index + 1;

			// Parse any inline SQL remaining on the same line after '-- else'
			// using the same block stack and original SQL offsets.
			if (hasNonWhitespace(afterElse, end)) {
				final TokenBuffer outerTokens = this.tokens;
				final boolean prevInLineElse = this.inLineElse;
				final TokenBuffer inlineTokens = SqlScanner.scanRange(sql, afterElse, end, settings);
				this.tokens = inlineTokens;
				this.staticTokenFloor = 0;
				this.inLineElse = true;
				try {
					parseCurrentTokens();
					flushStatic();
				} finally {
					this.inLineElse = prevInLineElse;
					this.tokens = outerTokens;
					this.staticTokenFloor = index + 1;
				}
			}
			return index + 1;
		}

		private boolean hasNonWhitespace(final int start, final int end) {
			for (int p = start; p < end; p++) {
				if (!isWhitespace(sql.charAt(p))) {
					return true;
				}
			}
			return false;
		}

		private boolean isAtLineStart(final int offset) {
			int p = offset - 1;
			while (p >= 0) {
				final char c = sql.charAt(p);
				if (c == '\n' || c == '\r') {
					return true;
				}
				if (c != ' ' && c != '\t') {
					return false;
				}
				p--;
			}
			return true;
		}

		/**
		 * Strips indentation spaces immediately before a line branch so we match
		 * existing whitespace behavior cleanly while preserving preceding newlines.
		 */
		private void trimTrailingHorizontalSpacesOfCurrentLine(final int lineBranchStart) {
			final int sStart = currentStaticStart();
			final int sEnd = currentStaticEnd();
			if (sStart < 0 || sEnd != lineBranchStart) {
				return;
			}
			int trimmedEnd = sEnd;
			while (trimmedEnd > sStart) {
				final char c = sql.charAt(trimmedEnd - 1);
				if (c == ' ' || c == '\t') {
					trimmedEnd--;
				} else {
					break;
				}
			}
			setCurrentStaticRange(trimmedEnd > sStart ? sStart : -1, trimmedEnd > sStart ? trimmedEnd : -1);
		}

		private int handleBlockComment(final int index) {
			final int start = tokens.start(index);
			final int end = tokens.end(index);
			if (tokens.isUnterminated(index)) {
				if (inLineElse) {
					throw parseError(
							"Unterminated block comment on '-- else' line; keep the comment on one line or use /*else*/",
							start, -1);
				}
				throw parseError("Unterminated block comment", start, -1);
			}
			// 1. Opaque vendor comments (/*+, /*!, /*M!, /*T!, /**)
			if (SqlScanner.isOpaqueBlockComment(sql, start, end)) {
				appendStatic(start, end);
				return index + 1;
			}
			final int bodyStart = start + 2;
			final int bodyEnd = end - 2;
			if (bodyStart >= bodyEnd) {
				appendStatic(start, end);
				return index + 1;
			}
			final char first = sql.charAt(bodyStart);

			// Leading whitespace protects an ordinary comment, with one narrow diagnostic exception.
			if (isWhitespace(first)) {
				return handleLeadingSpaceComment(index, start, end, bodyStart, bodyEnd);
			}

			// 2. Reserved control words (if, else, elseif, for, end, include)
			final int reservedNext = tryReservedControlWord(index, start, end, bodyStart, bodyEnd);
			if (reservedNext >= 0) {
				return reservedNext;
			}

			// 3. % directives
			if (first == '%') {
				return handlePercentDirective(index, start, end, bodyStart, bodyEnd);
			}

			// 4. Legacy directives kept until Phase 5 (VALUES, ROWS=, ROW, query, @)
			final int legacyNext = tryLegacyDirective(index, start, end, bodyStart, bodyEnd);
			if (legacyNext >= 0) {
				return legacyNext;
			}

			// 5. # or $ output directives (kept in Phase 3 semantics until Phase 5)
			if (first == '#') {
				return handleOutputVariable(index, start, end, bodyStart + 1, bodyEnd);
			}
			if (first == '$') {
				return handleReplaceVariable(index, start, end, bodyStart + 1, bodyEnd);
			}

			// 6. Unprefixed bind candidate or ordinary comment
			return handleBindCandidate(index, start, end, bodyStart, bodyEnd);
		}

		private int handleLeadingSpaceComment(final int index, final int start, final int end,
				final int bodyStart, final int bodyEnd) {
			// Narrow diagnostic: /* name */0 (single MVEL identifier, sample immediately after */ without whitespace).
			final String trimmed = sql.substring(bodyStart, bodyEnd).trim();
			if (isSingleVariableIdentifier(trimmed) && index + 1 < tokens.size()
					&& tokens.start(index + 1) == end && tokens.kind(index + 1) != Kind.WHITESPACE) {
				final SampleMatch sample = tryMatchSample(index + 1);
				if (sample != null) {
					throw parseError("Ambiguous spaced comment before sample: /* " + trimmed + " */. "
							+ "Write /*" + trimmed + "*/sample to bind, or /* " + trimmed + " */ sample for a comment",
							start, -1);
				}
			}
			appendStatic(start, end);
			return index + 1;
		}

		private int tryReservedControlWord(final int index, final int start, final int end,
				final int bodyStart, final int bodyEnd) {
			if (matchesKeywordAt(bodyStart, bodyEnd, "IF")) {
				final int after = bodyStart + 2;
				if (after >= bodyEnd) {
					throw parseError("Missing condition in /*if*/ directive", start, -1);
				}
				final char nextChar = sql.charAt(after);
				if (!isWhitespace(nextChar) && nextChar != '(') {
					// e.g. /*ifEnabled*/ is a variable, not reserved word (already prevented by matchesKeywordAt,
					// but guard non-space/non-paren punctuation like /*if.x*/).
					return -1;
				}
				final String cond = sql.substring(after, bodyEnd).trim();
				if (cond.isEmpty()) {
					throw parseError("Empty condition in /*if*/ directive", start, -1);
				}
				validateMvelExpression(cond, after);
				final IfNode node = new IfNode();
				node.setIndex(start);
				node.setMatchText(sql.substring(start, end));
				node.setSql(node.getMatchText());
				node.setExpression(cond);
				addDirectiveNode(node, index + 1);
				stack.push(new BlockFrame(node, start));
				return index + 1;
			}
			if (matchesKeywordAt(bodyStart, bodyEnd, "ELSEIF")) {
				throw parseError("Use /*else if ...*/ instead of /*elseif ...*/", start,
						stack.isEmpty() ? -1 : stack.peek().openerOffset);
			}
			if (matchesKeywordAt(bodyStart, bodyEnd, "ELSE")) {
				if (stack.isEmpty()) {
					throw parseError("/*else*/ without matching /*if*/", start, -1);
				}
				final BlockFrame frame = stack.peek();
				if (!(frame.block instanceof IfNode ifNode)) {
					throw parseError("/*else*/ is only allowed inside /*if*/", start, frame.openerOffset);
				}
				final int afterElse = skipHorizontalSpaces(bodyStart + 4, bodyEnd);
				if (afterElse < bodyEnd && matchesKeywordAt(afterElse, bodyEnd, "IF")) {
					if (ifNode.getElseNode() != null) {
						throw parseError("/*else if*/ cannot follow else", start, frame.openerOffset);
					}
					final int afterIf = afterElse + 2;
					if (afterIf >= bodyEnd || (!isWhitespace(sql.charAt(afterIf)) && sql.charAt(afterIf) != '(')) {
						throw parseError("Missing condition in /*else if*/ directive", start, frame.openerOffset);
					}
					final String cond = sql.substring(afterIf, bodyEnd).trim();
					if (cond.isEmpty()) {
						throw parseError("Empty condition in /*else if*/ directive", start, frame.openerOffset);
					}
					validateMvelExpression(cond, afterIf);
					flushStatic();
					final ElseIfNode branch = new ElseIfNode();
					branch.setIndex(start);
					branch.setSourceSql(sql);
					branch.setMatchText(sql.substring(start, end));
					branch.setSql(branch.getMatchText());
					branch.setExpression(cond);
					branch.setNestedLevel(currentNestedLevel());
					branch.setParent(ifNode);
					ifNode.getElseIfNodes().add(branch);
					frame.activeBranch = branch;
					staticTokenFloor = index + 1;
					return index + 1;
				}
				if (afterElse < bodyEnd) {
					throw parseError("Unexpected text in /*else*/ directive: " + sql.substring(start, end),
							start, frame.openerOffset);
				}
				if (ifNode.getElseNode() != null) {
					throw parseError("Duplicate else branch", start, frame.openerOffset);
				}
				flushStatic();
				final ElseNode branch = new ElseNode();
				branch.setIndex(start);
				branch.setSourceSql(sql);
				branch.setMatchText(sql.substring(start, end));
				branch.setSql(branch.getMatchText());
				branch.setNestedLevel(currentNestedLevel());
				ifNode.setElseNode(branch);
				frame.activeBranch = branch;
				staticTokenFloor = index + 1;
				return index + 1;
			}
			if (matchesKeywordAt(bodyStart, bodyEnd, "END")) {
				final int afterEnd = skipHorizontalSpaces(bodyStart + 3, bodyEnd);
				if (afterEnd < bodyEnd) {
					// e.g. /*end.x*/ is a property expression, not /*end*/; only reject if whitespace separated.
					if (bodyStart + 3 < bodyEnd && !isWhitespace(sql.charAt(bodyStart + 3))) {
						return -1;
					}
					throw parseError("Unexpected text in /*end*/ directive: " + sql.substring(start, end),
							start, stack.isEmpty() ? -1 : stack.peek().openerOffset);
				}
				if (stack.isEmpty()) {
					throw parseError("/*end*/ without matching block opener", start, -1);
				}
				flushStatic();
				stack.pop();
				staticTokenFloor = index + 1;
				return index + 1;
			}
			if (matchesKeywordAt(bodyStart, bodyEnd, "FOR")) {
				final int afterFor = bodyStart + 3;
				if (afterFor < bodyEnd && !isWhitespace(sql.charAt(afterFor)) && sql.charAt(afterFor) != '(') {
					return -1;
				}
				String spec = sql.substring(afterFor, bodyEnd).trim();
				if (spec.startsWith("(") && spec.endsWith(")")) {
					spec = spec.substring(1, spec.length() - 1).trim();
				}
				final int colon = findTopLevelChar(spec, ':');
				if (colon < 0) {
					throw parseError("Malformed /*for*/ directive (expected 'name : expr'): "
							+ sql.substring(start, end), start, -1);
				}
				final String varName = spec.substring(0, colon).trim();
				final String expr = spec.substring(colon + 1).trim();
				if (!isSingleVariableIdentifier(varName) || expr.isEmpty()) {
					throw parseError("Malformed /*for*/ directive (expected 'name : expr'): "
							+ sql.substring(start, end), start, -1);
				}
				validateMvelExpression(expr, afterFor);
				final ForNode node = new ForNode();
				node.setIndex(start);
				node.setMatchText(sql.substring(start, end));
				node.setSql(node.getMatchText());
				node.setVariableName(varName);
				node.setExpression(expr);
				addDirectiveNode(node, index + 1);
				stack.push(new BlockFrame(node, start));
				return index + 1;
			}
			if (matchesKeywordAt(bodyStart, bodyEnd, "INCLUDE")) {
				final int afterInc = bodyStart + 7;
				if (afterInc < bodyEnd && !isWhitespace(sql.charAt(afterInc))
						&& sql.charAt(afterInc) != '\'' && sql.charAt(afterInc) != '"') {
					return -1;
				}
				final String target = sql.substring(afterInc, bodyEnd).trim();
				if (target.length() < 2 || !((target.startsWith("'") && target.endsWith("'"))
						|| (target.startsWith("\"") && target.endsWith("\"")))) {
					throw parseError("SQL include requires a quoted SQL ID: " + sql.substring(start, end), start, -1);
				}
				final IncludeNode node = new IncludeNode();
				node.setIndex(start);
				node.setMatchText(sql.substring(start, end));
				node.setSql(node.getMatchText());
				node.setExpression(target);
				addDirectiveNode(node, index + 1);
				return index + 1;
			}
			return -1;
		}

		private int handlePercentDirective(final int index, final int start, final int end,
				final int bodyStart, final int bodyEnd) {
			final int nameStart = bodyStart + 1;
			if (matchesKeywordAt(nameStart, bodyEnd, "COUNT")
					&& skipHorizontalSpaces(nameStart + 5, bodyEnd) == bodyEnd) {
				// Preserve /*%count*/ for CountSqlConverter.
				appendStatic(start, end);
				return index + 1;
			}
			throw parseError("Unknown % directive: " + sql.substring(start, end), start, -1);
		}

		private int tryLegacyDirective(final int index, final int start, final int end,
				final int bodyStart, final int bodyEnd) {
			final char first = sql.charAt(bodyStart);
			// /*VALUES*/ VALUES ... /*END*/
			if ((first == 'V' || first == 'v') && matchesKeywordAt(bodyStart, bodyEnd, "VALUES")
					&& skipHorizontalSpaces(bodyStart + 6, bodyEnd) == bodyEnd) {
				int next = index + 1;
				if (next < tokens.size() && tokens.kind(next) == Kind.WHITESPACE) {
					next++;
				}
				if (next < tokens.size() && tokens.matchesKeyword(next, "VALUES")) {
					final int valuesEnd = tokens.end(next);
					final ValuesBindVariableNode node = new ValuesBindVariableNode();
					node.setIndex(start);
					node.setMatchText(sql.substring(start, valuesEnd));
					node.setSql(node.getMatchText());
					node.setExpression(tokens.text(next));
					addDirectiveNode(node, next + 1);
					stack.push(new BlockFrame(node, start));
					return next + 1;
				}
			}
			// /*ROWS=(...)*/
			if (first == 'R' && bodyEnd - bodyStart >= 7
					&& sql.regionMatches(bodyStart, "ROWS=(", 0, 6) && sql.charAt(bodyEnd - 1) == ')') {
				final String selector = sql.substring(bodyStart + 6, bodyEnd - 1);
				final RowsEqualsBindVariableNode node = parseRowsEquals(start, end, selector);
				addDirectiveNode(node, index + 1);
				return index + 1;
			}
			// /*ROW <op> (...)*/
			if (first == 'R' && bodyEnd - bodyStart >= 6
					&& sql.regionMatches(bodyStart, "ROW", 0, 3) && sql.charAt(bodyEnd - 1) == ')') {
				final RowComparisonOperatorBindVariableNode node = tryParseRowComparison(start, end, bodyStart + 3,
						bodyEnd - 1);
				if (node != null) {
					addDirectiveNode(node, index + 1);
					return index + 1;
				}
			}
			// /*query(...)*/
			if (first == 'q' && bodyEnd - bodyStart >= 7 && sql.regionMatches(bodyStart, "query", 0, 5)) {
				final int openParen = skipHorizontalSpaces(bodyStart + 5, bodyEnd);
				int closeParen = bodyEnd - 1;
				while (closeParen > openParen && isWhitespace(sql.charAt(closeParen))) {
					closeParen--;
				}
				if (openParen < closeParen && sql.charAt(openParen) == '(' && sql.charAt(closeParen) == ')') {
					final String inner = sql.substring(openParen + 1, closeParen);
					final QueryNode node = parseQueryNode(start, end, inner);
					addDirectiveNode(node, index + 1);
					return index + 1;
				}
			}
			// /*@in ...*/, /*@out ...*/, /*@...@*/
			if (first == '@') {
				if (bodyEnd - bodyStart > 3 && sql.regionMatches(bodyStart, "@in", 0, 3)
						&& isWhitespace(sql.charAt(bodyStart + 3))) {
					final InputStreamNode node = new InputStreamNode();
					node.setIndex(start);
					node.setMatchText(sql.substring(start, end));
					node.setSql(node.getMatchText());
					node.setExpression(sql.substring(bodyStart + 3, bodyEnd));
					addDirectiveNode(node, index + 1);
					return index + 1;
				}
				if (bodyEnd - bodyStart > 4 && sql.regionMatches(bodyStart, "@out", 0, 4)
						&& isWhitespace(sql.charAt(bodyStart + 4))) {
					final OutputStreamNode node = new OutputStreamNode();
					node.setIndex(start);
					node.setMatchText(sql.substring(start, end));
					node.setSql(node.getMatchText());
					node.setExpression(sql.substring(bodyStart + 4, bodyEnd));
					addDirectiveNode(node, index + 1);
					return index + 1;
				}
				if (bodyEnd - bodyStart >= 3 && sql.charAt(bodyEnd - 1) == '@') {
					final ParameterMarkerNode node = new ParameterMarkerNode();
					node.setIndex(start);
					node.setMatchText(sql.substring(start, end));
					node.setSql(node.getMatchText());
					node.setExpression(sql.substring(bodyStart + 1, bodyEnd - 1));
					addDirectiveNode(node, index + 1);
					return index + 1;
				}
			}
			return -1;
		}

		private int handleOutputVariable(final int index, final int start, final int end,
				final int exprStart, final int exprEnd) {
			final String expr = sql.substring(exprStart, exprEnd);
			final OutputVariableNode node = new OutputVariableNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			node.setExpression(expr);
			addDirectiveNode(node, index + 1);
			return index + 1;
		}

		private int handleReplaceVariable(final int index, final int start, final int end,
				final int exprStart, final int exprEnd) {
			// Legacy Phase-3 replacement sample: contiguous non-whitespace, non-'(' tokens immediately after */.
			int next = index + 1;
			int sampleEnd = end;
			while (next < tokens.size()) {
				final Kind k = tokens.kind(next);
				if (k == Kind.WHITESPACE || k == Kind.LINE_COMMENT || k == Kind.BLOCK_COMMENT) {
					break;
				}
				if (k == Kind.SYMBOL && tokens.isSymbol(next, '(')) {
					break;
				}
				if (tokens.start(next) != sampleEnd) {
					break;
				}
				sampleEnd = tokens.end(next);
				next++;
			}
			if (sampleEnd == end) {
				// No adjacent sample token; preserve as comment (legacy behavior until Phase 5).
				appendStatic(start, end);
				return index + 1;
			}
			final ReplaceVariableNode node = new ReplaceVariableNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, sampleEnd));
			node.setSql(node.getMatchText());
			node.setExpression(sql.substring(exprStart, exprEnd));
			addDirectiveNode(node, next);
			return next;
		}

		private int handleBindCandidate(final int index, final int start, final int end,
				final int bodyStart, final int bodyEnd) {
			final int sampleStartIdx = skipSameLineHorizontalWhitespace(index + 1);
			final SampleMatch sample = sampleStartIdx >= 0 ? tryMatchSample(sampleStartIdx) : null;
			if (sample == null) {
				// Narrow diagnostic: /*name*/unsupportedToken (single identifier immediately before unsupported token).
				final String body = sql.substring(bodyStart, bodyEnd);
				final String trimmed = body.trim();
				if (isSingleVariableIdentifier(trimmed) && index + 1 < tokens.size()
						&& tokens.start(index + 1) == end) {
					final Kind nextKind = tokens.kind(index + 1);
					if (nextKind != Kind.WHITESPACE && nextKind != Kind.LINE_COMMENT && nextKind != Kind.BLOCK_COMMENT
							&& !isAllowedNonSampleDelimiter(index + 1)) {
						throw parseError("Unsupported sample token '" + tokens.text(index + 1)
								+ "' after /*" + trimmed + "*/. Use a supported sample literal, keyword, '?' or '(...)', "
								+ "or add a space after '/*' for a comment", tokens.start(index + 1), -1);
					}
				}
				appendStatic(start, end);
				return index + 1;
			}

			final String rawBody = sql.substring(bodyStart, bodyEnd);
			final ParsedBindExpr parsed = parseBindExpressionAndOptions(rawBody, start);

			// Token-based lookback for optional preceding column + operator.
			final ColumnOperatorLookback lookback = lookbackColumnOperator(index);
			final int matchStart;
			if (lookback != null) {
				// Trim captured column+operator from the pending static SQL.
				final int curStart = currentStaticStart();
				if (lookback.columnStart <= curStart) {
					setCurrentStaticRange(-1, -1);
				} else {
					setCurrentStaticRange(curStart, lookback.columnStart);
				}
				matchStart = lookback.columnStart;
			} else {
				matchStart = start;
			}

			final int matchEnd = tokens.end(sample.lastTokenIndex);
			final AbstractColumnNode node;
			if (sample.isList) {
				final BindVariableArrayNode arrayNode = new BindVariableArrayNode();
				arrayNode.setMatchText(sql.substring(matchStart, matchEnd));
				arrayNode.setSql(arrayNode.getMatchText());
				applyBindParams(arrayNode.getBindParameter(), parsed);
				arrayNode.setParameterDefinition(new ParameterDefinition(parsed.expression));
				arrayNode.expression = parsed.expression;
				node = arrayNode;
			} else {
				final BindVariableNode scalarNode = new BindVariableNode();
				scalarNode.setMatchText(sql.substring(matchStart, matchEnd));
				scalarNode.setSql(scalarNode.getMatchText());
				applyBindParams(scalarNode.getBindParameter(), parsed);
				scalarNode.setParameterDefinition(new ParameterDefinition(parsed.expression));
				scalarNode.expression = parsed.expression;
				node = scalarNode;
			}
			node.setIndex(matchStart);
			if (lookback != null) {
				node.setColumn(lookback.column);
				node.setOperator(lookback.operator);
			}
			addDirectiveNode(node, sample.lastTokenIndex + 1);
			return sample.lastTokenIndex + 1;
		}

		private boolean isAllowedNonSampleDelimiter(final int tokenIdx) {
			if (tokens.kind(tokenIdx) != Kind.SYMBOL || tokens.end(tokenIdx) - tokens.start(tokenIdx) != 1) {
				return false;
			}
			final char c = sql.charAt(tokens.start(tokenIdx));
			return c == ',' || c == ';' || c == ')' || c == ']' || c == '}';
		}

		private int skipSameLineHorizontalWhitespace(final int startIdx) {
			if (startIdx >= tokens.size()) {
				return -1;
			}
			if (tokens.kind(startIdx) != Kind.WHITESPACE) {
				return startIdx;
			}
			final int wsStart = tokens.start(startIdx);
			final int wsEnd = tokens.end(startIdx);
			for (int p = wsStart; p < wsEnd; p++) {
				final char c = sql.charAt(p);
				if (c == '\n' || c == '\r') {
					return -1;
				}
			}
			return startIdx + 1 < tokens.size() ? startIdx + 1 : -1;
		}

		private record SampleMatch(int lastTokenIndex, boolean isList) {
		}

		private SampleMatch tryMatchSample(final int idx) {
			if (idx >= tokens.size()) {
				return null;
			}
			final Kind kind = tokens.kind(idx);

			// 1. String literal
			if (kind == Kind.STRING_LITERAL) {
				if (tokens.isUnterminated(idx)) {
					throw parseError("Unterminated string literal sample", tokens.start(idx), -1);
				}
				return new SampleMatch(idx, false);
			}

			// 2. Number literal
			if (kind == Kind.NUMBER) {
				validateNumericSampleToken(idx);
				return new SampleMatch(idx, false);
			}

			// 3. Unary sign + number literal, '?' marker, or balanced parenthesized list
			if (kind == Kind.SYMBOL) {
				if (tokens.isSymbol(idx, '?')) {
					return new SampleMatch(idx, false);
				}
				if ((tokens.isSymbol(idx, '+') || tokens.isSymbol(idx, '-'))
						&& idx + 1 < tokens.size() && tokens.kind(idx + 1) == Kind.NUMBER
						&& tokens.start(idx + 1) == tokens.end(idx)) {
					validateNumericSampleToken(idx + 1);
					return new SampleMatch(idx + 1, false);
				}
				if (tokens.isSymbol(idx, '(')) {
					final int closeIdx = findMatchingCloseParen(idx);
					if (closeIdx < 0) {
						throw parseError("Unclosed parenthesized sample list", tokens.start(idx), -1);
					}
					return new SampleMatch(closeIdx, true);
				}
				return null;
			}

			if (kind != Kind.WORD) {
				return null;
			}

			// 4. Dialect default value literals (e.g. SYSDATETIME(), GETDATE())
			final int dialectEndIdx = tryMatchDialectDefaultLiteral(idx);
			if (dialectEndIdx >= 0) {
				return new SampleMatch(dialectEndIdx, false);
			}

			// 5. Boolean / NULL / DEFAULT keywords
			if (tokens.matchesKeyword(idx, "TRUE") || tokens.matchesKeyword(idx, "FALSE")
					|| tokens.matchesKeyword(idx, "NULL") || tokens.matchesKeyword(idx, "DEFAULT")) {
				return new SampleMatch(idx, false);
			}

			// 6. CURRENT_DATE / CURRENT_TIME / CURRENT_TIMESTAMP / LOCALTIME / LOCALTIMESTAMP [([precision])]
			if (tokens.matchesKeyword(idx, "CURRENT_DATE") || tokens.matchesKeyword(idx, "CURRENT_TIME")
					|| tokens.matchesKeyword(idx, "CURRENT_TIMESTAMP") || tokens.matchesKeyword(idx, "LOCALTIME")
					|| tokens.matchesKeyword(idx, "LOCALTIMESTAMP")) {
				final int endIdx = consumeOptionalPrecisionParens(idx);
				return new SampleMatch(endIdx, false);
			}

			// 7. Typed date/time/timestamp literals: DATE '...', TIME '...', DATETIME '...',
			//    TIMESTAMP '...', TIMESTAMP WITH TIME ZONE '...', TIME WITH TIME ZONE '...'
			if (tokens.matchesKeyword(idx, "DATE") || tokens.matchesKeyword(idx, "DATETIME")) {
				final int strIdx = skipWs(idx + 1);
				if (strIdx < tokens.size() && tokens.kind(strIdx) == Kind.STRING_LITERAL) {
					if (tokens.isUnterminated(strIdx)) {
						throw parseError("Unterminated date literal sample", tokens.start(strIdx), -1);
					}
					return new SampleMatch(strIdx, false);
				}
				return null;
			}
			if (tokens.matchesKeyword(idx, "TIME") || tokens.matchesKeyword(idx, "TIMESTAMP")) {
				int cur = skipWs(idx + 1);
				if (cur < tokens.size() && tokens.matchesKeyword(cur, "WITH")) {
					final int tIdx = skipWs(cur + 1);
					final int zIdx = tIdx < tokens.size() ? skipWs(tIdx + 1) : tokens.size();
					if (tIdx < tokens.size() && tokens.matchesKeyword(tIdx, "TIME")
							&& zIdx < tokens.size() && tokens.matchesKeyword(zIdx, "ZONE")) {
						cur = skipWs(zIdx + 1);
					}
				}
				if (cur < tokens.size() && tokens.kind(cur) == Kind.STRING_LITERAL) {
					if (tokens.isUnterminated(cur)) {
						throw parseError("Unterminated timestamp literal sample", tokens.start(cur), -1);
					}
					return new SampleMatch(cur, false);
				}
				return null;
			}

			// 8. INTERVAL [sign] '...' [UNIT [(n)] [TO UNIT [(n)]]]
			if (tokens.matchesKeyword(idx, "INTERVAL")) {
				int cur = skipWs(idx + 1);
				if (cur < tokens.size() && (tokens.isSymbol(cur, '+') || tokens.isSymbol(cur, '-'))) {
					cur = skipWs(cur + 1);
				}
				if (cur >= tokens.size() || tokens.kind(cur) != Kind.STRING_LITERAL) {
					return null;
				}
				if (tokens.isUnterminated(cur)) {
					throw parseError("Unterminated interval literal sample", tokens.start(cur), -1);
				}
				int last = cur;
				final int unit1 = skipWs(last + 1);
				if (unit1 < tokens.size() && isIntervalUnit(unit1)) {
					last = consumeOptionalPrecisionParens(unit1);
					final int toIdx = skipWs(last + 1);
					if (toIdx < tokens.size() && tokens.matchesKeyword(toIdx, "TO")) {
						final int unit2 = skipWs(toIdx + 1);
						if (unit2 < tokens.size() && isIntervalUnit(unit2)) {
							last = consumeOptionalPrecisionParens(unit2);
						}
					}
				}
				return new SampleMatch(last, false);
			}

			return null;
		}

		private int tryMatchDialectDefaultLiteral(final int startIdx) {
			if (dialectDefaultLiterals.isEmpty()) {
				return -1;
			}
			final int offset = tokens.start(startIdx);
			final int sqlLen = sql.length();
			for (final String lit : dialectDefaultLiterals) {
				final int len = lit.length();
				if (offset + len > sqlLen || !sql.regionMatches(true, offset, lit, 0, len)) {
					continue;
				}
				final int targetEnd = offset + len;
				// Advance tokens until reaching targetEnd exactly (ensures token boundary).
				int cur = startIdx;
				while (cur < tokens.size() && tokens.end(cur) < targetEnd) {
					cur++;
				}
				if (cur < tokens.size() && tokens.end(cur) == targetEnd) {
					return cur;
				}
			}
			return -1;
		}

		private int consumeOptionalPrecisionParens(final int keywordIdx) {
			final int open = skipWs(keywordIdx + 1);
			if (open >= tokens.size() || !tokens.isSymbol(open, '(')) {
				return keywordIdx;
			}
			int cur = skipWs(open + 1);
			if (cur < tokens.size() && tokens.isSymbol(cur, ')')) {
				return cur;
			}
			if (cur < tokens.size() && tokens.kind(cur) == Kind.NUMBER) {
				final int close = skipWs(cur + 1);
				if (close < tokens.size() && tokens.isSymbol(close, ')')) {
					return close;
				}
			}
			return keywordIdx;
		}

		private boolean isIntervalUnit(final int idx) {
			return tokens.matchesKeyword(idx, "YEAR") || tokens.matchesKeyword(idx, "MONTH")
					|| tokens.matchesKeyword(idx, "DAY") || tokens.matchesKeyword(idx, "HOUR")
					|| tokens.matchesKeyword(idx, "MINUTE") || tokens.matchesKeyword(idx, "SECOND");
		}

		private int skipWs(int idx) {
			while (idx < tokens.size() && tokens.kind(idx) == Kind.WHITESPACE) {
				idx++;
			}
			return idx;
		}

		private int findMatchingCloseParen(final int openIdx) {
			int depth = 1;
			for (int i = openIdx + 1; i < tokens.size(); i++) {
				final Kind k = tokens.kind(i);
				if (tokens.isUnterminated(i)) {
					throw parseError("Unterminated literal or comment inside parenthesized sample",
							tokens.start(i), tokens.start(openIdx));
				}
				if (k == Kind.SYMBOL) {
					if (tokens.isSymbol(i, '(')) {
						depth++;
					} else if (tokens.isSymbol(i, ')')) {
						depth--;
						if (depth == 0) {
							return i;
						}
					}
				}
			}
			return -1;
		}

		private record ColumnOperatorLookback(int columnStart, String column, String operator) {
		}

		private ColumnOperatorLookback lookbackColumnOperator(final int commentTokenIndex) {
			final int sStart = currentStaticStart();
			if (sStart < 0) {
				return null;
			}
			int idx = commentTokenIndex - 1;
			while (idx >= staticTokenFloor && tokens.kind(idx) == Kind.WHITESPACE) {
				idx--;
			}
			if (idx < staticTokenFloor || tokens.start(idx) < sStart) {
				return null;
			}

			// Match operator tokens backward.
			final String operator;
			int beforeOp;
			final Kind k = tokens.kind(idx);
			if (k == Kind.WORD) {
				if (tokens.matchesKeyword(idx, "IN") || tokens.matchesKeyword(idx, "LIKE")) {
					final String word = tokens.text(idx);
					int prev = idx - 1;
					while (prev >= staticTokenFloor && tokens.kind(prev) == Kind.WHITESPACE) {
						prev--;
					}
					if (prev >= staticTokenFloor && tokens.start(prev) >= sStart
							&& tokens.matchesKeyword(prev, "NOT")) {
						operator = tokens.text(prev) + " " + word;
						beforeOp = prev - 1;
					} else {
						operator = word;
						beforeOp = idx - 1;
					}
				} else if (tokens.matchesKeyword(idx, "REGEXP")) {
					operator = tokens.text(idx);
					beforeOp = idx - 1;
				} else {
					return null;
				}
			} else if (k == Kind.SYMBOL && tokens.end(idx) - tokens.start(idx) == 1) {
				final char c2 = sql.charAt(tokens.start(idx));
				if (c2 != '=' && c2 != '>' && c2 != '<') {
					return null;
				}
				if (idx - 1 >= staticTokenFloor && tokens.start(idx - 1) >= sStart
						&& tokens.kind(idx - 1) == Kind.SYMBOL
						&& tokens.end(idx - 1) == tokens.start(idx)) {
					final char c1 = sql.charAt(tokens.start(idx - 1));
					if ((c2 == '=' && (c1 == '>' || c1 == '<' || c1 == '!' || c1 == '^'))
							|| (c2 == '>' && c1 == '<')) {
						operator = sql.substring(tokens.start(idx - 1), tokens.end(idx));
						beforeOp = idx - 2;
					} else {
						return null;
					}
				} else {
					operator = String.valueOf(c2);
					beforeOp = idx - 1;
				}
			} else {
				return null;
			}

			// Skip whitespace before operator and match a qualified or simple column identifier.
			while (beforeOp >= staticTokenFloor && tokens.kind(beforeOp) == Kind.WHITESPACE) {
				beforeOp--;
			}
			if (beforeOp < staticTokenFloor || tokens.start(beforeOp) < sStart) {
				return null;
			}
			if (!isColumnIdentifierToken(beforeOp)) {
				return null;
			}
			final int columnEnd = tokens.end(beforeOp);
			int columnStart = tokens.start(beforeOp);
			int cur = beforeOp;
			while (true) {
				int dotIdx = cur - 1;
				while (dotIdx >= staticTokenFloor && tokens.kind(dotIdx) == Kind.WHITESPACE) {
					dotIdx--;
				}
				if (dotIdx < staticTokenFloor || tokens.start(dotIdx) < sStart || !tokens.isSymbol(dotIdx, '.')) {
					break;
				}
				int prevIdent = dotIdx - 1;
				while (prevIdent >= staticTokenFloor && tokens.kind(prevIdent) == Kind.WHITESPACE) {
					prevIdent--;
				}
				if (prevIdent < staticTokenFloor || tokens.start(prevIdent) < sStart
						|| !isColumnIdentifierToken(prevIdent)) {
					return null;
				}
				cur = prevIdent;
				columnStart = tokens.start(cur);
			}
			// Reject when the column is part of a larger expression (e.g. a::int, a + c, a COLLATE x).
			if (!isValidColumnPredecessor(cur, sStart)) {
				return null;
			}
			return new ColumnOperatorLookback(columnStart, sql.substring(columnStart, columnEnd), operator);
		}

		private boolean isValidColumnPredecessor(final int columnTokenIdx, final int sStart) {
			int prev = columnTokenIdx - 1;
			while (prev >= staticTokenFloor && tokens.kind(prev) == Kind.WHITESPACE) {
				prev--;
			}
			if (prev < staticTokenFloor || tokens.start(prev) < sStart) {
				return true;
			}
			final Kind k = tokens.kind(prev);
			if (k == Kind.LINE_COMMENT || k == Kind.BLOCK_COMMENT) {
				return true;
			}
			if (k == Kind.SYMBOL) {
				return tokens.isSymbol(prev, '(') || tokens.isSymbol(prev, ',') || tokens.isSymbol(prev, ';');
			}
			if (k == Kind.WORD) {
				return tokens.matchesKeyword(prev, "WHERE") || tokens.matchesKeyword(prev, "AND")
						|| tokens.matchesKeyword(prev, "OR") || tokens.matchesKeyword(prev, "NOT")
						|| tokens.matchesKeyword(prev, "ON") || tokens.matchesKeyword(prev, "HAVING")
						|| tokens.matchesKeyword(prev, "WHEN") || tokens.matchesKeyword(prev, "THEN")
						|| tokens.matchesKeyword(prev, "ELSE") || tokens.matchesKeyword(prev, "CASE")
						|| tokens.matchesKeyword(prev, "SELECT") || tokens.matchesKeyword(prev, "SET")
						|| tokens.matchesKeyword(prev, "FILTER") || tokens.matchesKeyword(prev, "RETURNING")
						|| tokens.matchesKeyword(prev, "VALUES") || tokens.matchesKeyword(prev, "CHECK")
						|| tokens.matchesKeyword(prev, "BY");
			}
			return false;
		}

		private void validateNumericSampleToken(final int idx) {
			final int s = tokens.start(idx);
			final int e = tokens.end(idx);
			if (!isValidNumericLiteral(s, e)) {
				throw parseError("Invalid numeric sample '" + sql.substring(s, e)
						+ "'. Add whitespace between the numeric sample and following SQL", s, -1);
			}
			if (idx + 1 < tokens.size() && tokens.start(idx + 1) == e && tokens.kind(idx + 1) == Kind.WORD) {
				throw parseError("Invalid numeric sample '" + sql.substring(s, tokens.end(idx + 1))
						+ "'. Add whitespace between the numeric sample and following SQL", s, -1);
			}
		}

		private boolean isValidNumericLiteral(final int start, final int end) {
			if (start >= end) {
				return false;
			}
			int p = start;
			// Hexadecimal: 0x[0-9a-fA-F](_?[0-9a-fA-F])*
			if (sql.charAt(p) == '0' && p + 1 < end && (sql.charAt(p + 1) == 'x' || sql.charAt(p + 1) == 'X')) {
				p += 2;
				if (p >= end || !isHexDigit(sql.charAt(p))) {
					return false;
				}
				while (p < end) {
					final char c = sql.charAt(p);
					if (isHexDigit(c)) {
						p++;
					} else if (c == '_' && p + 1 < end && isHexDigit(sql.charAt(p + 1))) {
						p++;
					} else {
						return false;
					}
				}
				return true;
			}
			// Decimal integer/fraction/exponent: digits(_digits)*(.digits(_digits)*)?([eE][+-]?digits(_digits)*)?
			boolean hasDigits = false;
			while (p < end) {
				final char c = sql.charAt(p);
				if (c >= '0' && c <= '9') {
					hasDigits = true;
					p++;
				} else if (c == '_' && hasDigits && p + 1 < end && sql.charAt(p + 1) >= '0' && sql.charAt(p + 1) <= '9') {
					p++;
				} else {
					break;
				}
			}
			if (p < end && sql.charAt(p) == '.') {
				p++;
				boolean hasFrac = false;
				while (p < end) {
					final char c = sql.charAt(p);
					if (c >= '0' && c <= '9') {
						hasFrac = true;
						p++;
					} else if (c == '_' && hasFrac && p + 1 < end && sql.charAt(p + 1) >= '0' && sql.charAt(p + 1) <= '9') {
						p++;
					} else {
						break;
					}
				}
				hasDigits = hasDigits || hasFrac;
			}
			if (!hasDigits) {
				return false;
			}
			if (p < end && (sql.charAt(p) == 'e' || sql.charAt(p) == 'E')) {
				p++;
				if (p < end && (sql.charAt(p) == '+' || sql.charAt(p) == '-')) {
					p++;
				}
				boolean hasExp = false;
				while (p < end) {
					final char c = sql.charAt(p);
					if (c >= '0' && c <= '9') {
						hasExp = true;
						p++;
					} else if (c == '_' && hasExp && p + 1 < end && sql.charAt(p + 1) >= '0' && sql.charAt(p + 1) <= '9') {
						p++;
					} else {
						break;
					}
				}
				if (!hasExp) {
					return false;
				}
			}
			return p == end;
		}

		private static boolean isHexDigit(final char c) {
			return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
		}

		private boolean isColumnIdentifierToken(final int idx) {
			final Kind k = tokens.kind(idx);
			if (k == Kind.QUOTED_IDENTIFIER) {
				return true;
			}
			if (k != Kind.WORD) {
				return false;
			}
			// Never treat SQL clause/boolean keywords as a column name.
			return !(tokens.matchesKeyword(idx, "NOT") || tokens.matchesKeyword(idx, "AND")
					|| tokens.matchesKeyword(idx, "OR") || tokens.matchesKeyword(idx, "WHERE")
					|| tokens.matchesKeyword(idx, "SELECT") || tokens.matchesKeyword(idx, "WHEN")
					|| tokens.matchesKeyword(idx, "CASE") || tokens.matchesKeyword(idx, "THEN")
					|| tokens.matchesKeyword(idx, "ELSE") || tokens.matchesKeyword(idx, "SET"));
		}

		private record ParsedBindExpr(String expression, DataType dataType, ParameterDirection direction) {
		}

		private ParsedBindExpr parseBindExpressionAndOptions(final String rawBody, final int commentStart) {
			final List<String> parts = splitTopLevelSemicolons(rawBody);
			final String expr = parts.get(0).trim();
			if (expr.isEmpty()) {
				throw parseError("Empty bind expression", commentStart, -1);
			}
			validateMvelExpression(expr, commentStart);
			DataType dataType = null;
			ParameterDirection direction = null;
			final Set<String> seenKeys = new HashSet<>();
			for (int i = 1; i < parts.size(); i++) {
				final String part = parts.get(i).trim();
				if (part.isEmpty()) {
					continue;
				}
				final int eq = part.indexOf('=');
				if (eq <= 0 || eq == part.length() - 1) {
					throw parseError("Invalid bind option '" + part + "' in /*" + rawBody + "*/", commentStart, -1);
				}
				final String key = part.substring(0, eq).trim();
				final String val = part.substring(eq + 1).trim();
				final String lowerKey = key.toLowerCase(Locale.ROOT);
				if (!seenKeys.add(lowerKey)) {
					throw parseError("Duplicate bind option '" + key + "' in /*" + rawBody + "*/", commentStart, -1);
				}
				if ("type".equals(lowerKey)) {
					try {
						dataType = DataType.valueOf(val);
					} catch (final IllegalArgumentException e) {
						throw parseError("Invalid data type '" + val + "' in /*" + rawBody + "*/", commentStart, -1, e);
					}
				} else if ("direction".equals(lowerKey)) {
					try {
						direction = ParameterDirection.valueOf(val);
					} catch (final IllegalArgumentException e) {
						throw parseError("Invalid direction '" + val + "' in /*" + rawBody + "*/", commentStart, -1, e);
					}
				} else {
					throw parseError("Unknown bind option '" + key + "' in /*" + rawBody + "*/", commentStart, -1);
				}
			}
			return new ParsedBindExpr(expr, dataType, direction);
		}

		private static void applyBindParams(final BindParameter target, final ParsedBindExpr parsed) {
			target.setName(parsed.expression);
			if (parsed.dataType != null) {
				target.setDataType(parsed.dataType);
			}
			if (parsed.direction != null) {
				target.setDirection(parsed.direction);
			}
		}

		private void validateMvelExpression(final String expr, final int offset) {
			if (isSimplePropertyPath(expr)) {
				return;
			}
			if (Boolean.TRUE.equals(VALID_MVEL_CACHE.get(expr))) {
				return;
			}
			try {
				CachedMvelEvaluator.getInstance().compile(expr);
				VALID_MVEL_CACHE.putIfAbsent(expr, Boolean.TRUE);
			} catch (final RuntimeException e) {
				throw parseError("Invalid MVEL expression '" + expr
						+ "'. Add a space after '/*' if this is a plain SQL comment", offset, -1, e);
			}
		}

		private RowsEqualsBindVariableNode parseRowsEquals(final int start, final int end, final String selector) {
			final RowsEqualsBindVariableNode node = new RowsEqualsBindVariableNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			node.setExpression(selector);
			final String[] args = selector.trim().split("\\s*;\\s*");
			final Map<String, String> keyMap = CommonUtils.parseKeyValue(args);
			node.setTarget(keyMap.get("target"));
			node.setKeyType(ColumnSelectionStrategy.parse(keyMap.get("keyType")));
			node.setPrefix(keyMap.get("prefix"));
			final String colsArg = CommonUtils.unwrap(keyMap.get("columns"), "(", ")");
			if (!CommonUtils.isEmpty(colsArg)) {
				final List<String> columns = CommonUtils.list();
				for (final String col : colsArg.split("\\s*,\\s*")) {
					final String trimmed = CommonUtils.trim(col);
					if (!CommonUtils.isEmpty(trimmed)) {
						columns.add(trimmed);
					}
				}
				node.setColumns(columns);
			}
			final String mapArg = CommonUtils.unwrap(keyMap.get("mapping"), "(", ")");
			if (!CommonUtils.isEmpty(mapArg)) {
				final Map<String, String> mapping = CommonUtils.upperMap();
				for (final String entry : mapArg.trim().split("\\s*,\\s*")) {
					final String trimmed = entry.trim();
					if (!CommonUtils.isEmpty(trimmed)) {
						final String[] pair = trimmed.split("\\s*->\\s*");
						mapping.put(pair[0], pair[1]);
					}
				}
				node.setMapping(mapping);
			}
			return node;
		}

		private RowComparisonOperatorBindVariableNode tryParseRowComparison(final int start, final int end,
				final int afterRow, final int closeParenPos) {
			int p = skipHorizontalSpaces(afterRow, closeParenPos);
			final String op;
			if (p + 1 < closeParenPos && (sql.regionMatches(p, ">=", 0, 2) || sql.regionMatches(p, "<=", 0, 2))) {
				op = sql.substring(p, p + 2);
				p += 2;
			} else if (p < closeParenPos && (sql.charAt(p) == '>' || sql.charAt(p) == '<' || sql.charAt(p) == '=')) {
				op = sql.substring(p, p + 1);
				p += 1;
			} else {
				return null;
			}
			p = skipHorizontalSpaces(p, closeParenPos);
			if (p >= closeParenPos || sql.charAt(p) != '(') {
				return null;
			}
			final String selector = sql.substring(p + 1, closeParenPos);
			final RowComparisonOperatorBindVariableNode node = new RowComparisonOperatorBindVariableNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			node.setExpression(selector);
			node.setRowComparisonOperator(RowComparisonOperator.parse(op));
			final String[] args = selector.trim().split("\\s*;\\s*");
			final Map<String, String> keyMap = CommonUtils.parseKeyValue(args);
			node.setTarget(keyMap.get("target"));
			node.setKeyType(ColumnSelectionStrategy.parse(keyMap.get("keyType")));
			node.setPrefix(keyMap.get("prefix"));
			String columnsArg = keyMap.get("columns");
			if (!CommonUtils.isEmpty(columnsArg)) {
				columnsArg = columnsArg.trim();
				if (columnsArg.startsWith("(") && columnsArg.endsWith(")")) {
					columnsArg = columnsArg.substring(1, columnsArg.length() - 1);
				}
				final Set<String> columns = CommonUtils.linkedSet();
				for (final String col : columnsArg.split("\\s*,\\s*")) {
					final String trimmed = CommonUtils.trim(col);
					if (!CommonUtils.isEmpty(trimmed)) {
						columns.add(trimmed);
					}
				}
				node.setColumns(columns);
			}
			return node;
		}

		private QueryNode parseQueryNode(final int start, final int end, final String inner) {
			final QueryNode node = new QueryNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			node.setExpression(inner);
			for (final String param : inner.trim().split("\\s*,\\s*")) {
				final String[] pair = param.split("\\s*=\\s*");
				if (pair.length != 2) {
					continue;
				}
				if ("fetchSize".equalsIgnoreCase(pair[0])) {
					node.setFetchSize(Integer.valueOf(pair[1]));
				} else if ("resultSetType".equalsIgnoreCase(pair[0])) {
					node.setResultSetType(ResultSetType.parse(pair[1]));
				} else if ("resultSetConcurrency".equalsIgnoreCase(pair[0])) {
					node.setResultSetConcurrency(ResultSetConcurrency.parse(pair[1]));
				} else if ("resultSetHoldability".equalsIgnoreCase(pair[0])) {
					node.setResultSetHoldability(ResultSetHoldability.parse(pair[1]));
				} else if ("generatedKey".equalsIgnoreCase(pair[0])) {
					node.setGeneratedKey(GeneratedKey.parse(pair[1]));
				} else if ("fetchDirection".equalsIgnoreCase(pair[0])) {
					node.setFetchDirection(FetchDirection.parse(pair[1]));
				}
			}
			return node;
		}

		private int skipHorizontalSpaces(int p, final int limit) {
			while (p < limit && (sql.charAt(p) == ' ' || sql.charAt(p) == '\t')) {
				p++;
			}
			return p;
		}

		private boolean matchesKeywordAt(final int pos, final int limit, final String upperKeyword) {
			final int len = upperKeyword.length();
			if (pos + len > limit) {
				return false;
			}
			if (!SqlScanner.matchesAsciiIgnoreCase(sql, pos, pos + len, upperKeyword)) {
				return false;
			}
			if (pos + len < limit && isIdentPart(sql.charAt(pos + len))) {
				return false;
			}
			return true;
		}

		private SqlParseException parseError(final String message, final int offset, final int openerOffset) {
			return parseError(message, offset, openerOffset, null);
		}

		private SqlParseException parseError(final String message, final int offset, final int openerOffset,
				final Throwable cause) {
			final int[] loc = lineAndColumn(sql, offset);
			if (openerOffset >= 0) {
				final int[] opener = lineAndColumn(sql, openerOffset);
				return new SqlParseException(message, loc[0], loc[1], opener[0], opener[1], cause);
			}
			return new SqlParseException(message, loc[0], loc[1], 0, 0, cause);
		}
	}

	private static int[] lineAndColumn(final String sql, final int offset) {
		final int bound = Math.max(0, Math.min(offset, sql.length()));
		int line = 1;
		int lastNl = -1;
		for (int i = 0; i < bound; i++) {
			if (sql.charAt(i) == '\n') {
				line++;
				lastNl = i;
			}
		}
		return new int[] { line, bound - lastNl };
	}

	private static boolean isWhitespace(final char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B';
	}

	private static boolean isIdentStart(final char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c == '$';
	}

	private static boolean isIdentPart(final char c) {
		return isIdentStart(c) || (c >= '0' && c <= '9');
	}

	private static boolean isSingleVariableIdentifier(final String text) {
		if (text == null || text.isEmpty() || !isIdentStart(text.charAt(0))) {
			return false;
		}
		for (int i = 1; i < text.length(); i++) {
			if (!isIdentPart(text.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isSimplePropertyPath(final String text) {
		if (text == null || text.isEmpty() || !isIdentStart(text.charAt(0))) {
			return false;
		}
		boolean prevDot = false;
		for (int i = 1; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (c == '.') {
				if (prevDot || i + 1 == text.length()) {
					return false;
				}
				prevDot = true;
			} else if (prevDot) {
				if (!isIdentStart(c)) {
					return false;
				}
				prevDot = false;
			} else if (!isIdentPart(c)) {
				return false;
			}
		}
		return true;
	}

	private static int findTopLevelChar(final String text, final char target) {
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				if (c == '\\' && i + 1 < text.length()) {
					i++;
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(' || c == '[' || c == '{') {
				depth++;
			} else if (c == ')' || c == ']' || c == '}') {
				if (depth > 0) {
					depth--;
				}
			} else if (c == target && depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static List<String> splitTopLevelSemicolons(final String text) {
		final List<String> parts = new ArrayList<>(2);
		int start = 0;
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				if (c == '\\' && i + 1 < text.length()) {
					i++;
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(' || c == '[' || c == '{') {
				depth++;
			} else if (c == ')' || c == ']' || c == '}') {
				if (depth > 0) {
					depth--;
				}
			} else if (c == ';' && depth == 0) {
				parts.add(text.substring(start, i));
				start = i + 1;
			}
		}
		parts.add(text.substring(start));
		return parts;
	}

	private static Set<ParameterDefinition> collectParameters(final SqlNode root) {
		final Set<ParameterDefinition> result = new LinkedHashSet<>();
		final Set<String> loopLocals = new HashSet<>();
		collectParameters(root, loopLocals, result);
		return result;
	}

	private static void collectParameters(final Node node, final Set<String> loopLocals,
			final Set<ParameterDefinition> out) {
		if (node instanceof ForNode forNode) {
			extractRootIdentifiers(forNode.getExpression(), loopLocals, out);
			final String local = forNode.getVariableName();
			final String indexLocal = forNode.getIndexName();
			final boolean addedLocal = local != null && loopLocals.add(local);
			final boolean addedIndex = indexLocal != null && loopLocals.add(indexLocal);
			try {
				for (final Node child : forNode.getChildNodes()) {
					collectParameters(child, loopLocals, out);
				}
			} finally {
				if (addedLocal) {
					loopLocals.remove(local);
				}
				if (addedIndex) {
					loopLocals.remove(indexLocal);
				}
			}
			return;
		}
		if (node instanceof ParameterMarkerNode pm) {
			if (pm.getParameterDefinition() != null && pm.getParameterDefinition().getName() != null) {
				out.add(pm.getParameterDefinition());
			}
		} else if (node instanceof CommentNode cn) {
			final String expr = cn.getExpression();
			if (expr != null && !expr.isEmpty() && !(node instanceof IncludeNode)
					&& !(node instanceof QueryNode) && !(node instanceof ValuesBindVariableNode)
					&& !(node instanceof RowsEqualsBindVariableNode)
					&& !(node instanceof RowComparisonOperatorBindVariableNode)
					&& !(node instanceof ElseNode)) {
				extractRootIdentifiers(expr, loopLocals, out);
			}
		}
		for (final Node child : node.getChildNodes()) {
			collectParameters(child, loopLocals, out);
		}
		if (node instanceof IfNode ifNode) {
			for (final ElseIfNode branch : ifNode.getElseIfNodes()) {
				collectParameters(branch, loopLocals, out);
			}
			if (ifNode.getElseNode() != null) {
				collectParameters(ifNode.getElseNode(), loopLocals, out);
			}
		}
	}

	private static final Set<String> MVEL_RESERVED = Set.of("true", "false", "null", "new", "in", "is",
			"instanceof", "isEmpty", "isNotEmpty", "empty", "nil", "and", "or", "not");

	/**
	 * Extracts root variable names from an MVEL expression while skipping string
	 * literals, member accesses after '.', method calls and loop-local variables.
	 */
	private static void extractRootIdentifiers(final String expr, final Set<String> loopLocals,
			final Set<ParameterDefinition> out) {
		if (expr == null || expr.isEmpty()) {
			return;
		}
		final int len = expr.length();
		int i = 0;
		char quote = 0;
		while (i < len) {
			final char c = expr.charAt(i);
			if (quote != 0) {
				if (c == '\\' && i + 1 < len) {
					i += 2;
					continue;
				}
				if (c == quote) {
					quote = 0;
				}
				i++;
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
				i++;
				continue;
			}
			if (isIdentStart(c)) {
				final int start = i;
				i++;
				while (i < len && isIdentPart(expr.charAt(i))) {
					i++;
				}
				// Skip property names after '.' and method names before '('.
				int prev = start - 1;
				while (prev >= 0 && isWhitespace(expr.charAt(prev))) {
					prev--;
				}
				if (prev >= 0 && expr.charAt(prev) == '.') {
					continue;
				}
				int next = i;
				while (next < len && isWhitespace(expr.charAt(next))) {
					next++;
				}
				if (next < len && expr.charAt(next) == '(') {
					continue;
				}
				final String name = expr.substring(start, i);
				if (!MVEL_RESERVED.contains(name) && !loopLocals.contains(name)) {
					out.add(new ParameterDefinition(name));
				}
				continue;
			}
			i++;
		}
	}
}
