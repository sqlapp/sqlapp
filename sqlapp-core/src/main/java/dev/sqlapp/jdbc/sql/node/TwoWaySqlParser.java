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
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
import dev.sqlapp.data.db.sql.RowComparisonOperator;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.jdbc.sql.FetchDirection;
import dev.sqlapp.jdbc.sql.GeneratedKey;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.ResultSetConcurrency;
import dev.sqlapp.jdbc.sql.ResultSetHoldability;
import dev.sqlapp.jdbc.sql.ResultSetType;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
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

	private static final Pattern MODEL_REFERENCE = Pattern
			.compile("\\s*(?:ref|source)(?![\\p{L}\\p{N}_$])");
	private static final Pattern REMOVED_ROWS = Pattern.compile("ROWS\\s*=\\s*\\(");
	private static final Pattern REMOVED_ROW = Pattern.compile("ROW\\s*(?:<=|>=|=|<|>)\\s*\\(");
	private static final Pattern REMOVED_QUERY = Pattern.compile("query\\s*\\([^)]*=");
	private static final Pattern REMOVED_STREAM = Pattern.compile("@(?:in|out)\\s");
	/** Words that follow a {@code $} output only when its sample was left out. */
	private static final Set<String> CLAUSE_KEYWORDS = Set.of("SELECT", "FROM", "WHERE", "GROUP", "HAVING", "ORDER",
			"UNION", "JOIN", "ON", "SET", "VALUES", "INTO", "LIMIT", "OFFSET", "FETCH");

	private TwoWaySqlParser() {
	}

	/** Parses {@code sql} into an immutable {@link SqlNode} tree. */
	public static SqlNode parse(final Dialect dialect, final SqlType sqlType, final String sql) {
		final SqlNode root = new SqlNode(sqlType, SqlEvaluationOptions.of(dialect));
		if (sql == null || sql.isEmpty()) {
			root.setSourceSql(sql == null ? "" : sql);
			root.freeze();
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
			root.freeze();
			return root;
		}
		final SqlLexicalSettings settings = dialect != null
				? dialect.getSqlLexicalSettings()
				: SqlLexicalSettings.standard();
		final List<String> dialectDefaultLiterals = getDialectDefaultLiterals(dialect);
		final TokenBuffer tokens = SqlScanner.scan(sql, settings);
		final ParserState state = new ParserState(dialect, sql, settings, dialectDefaultLiterals, tokens, root);
		state.parseAll();
		root.freeze();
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
		private final Dialect dialect;
		private final List<String> dialectDefaultLiterals;
		private TokenBuffer tokens;
		private final SqlNode root;
		private final Deque<BlockFrame> stack = new ArrayDeque<>();
		private int rootStaticStart = -1;
		private int rootStaticEnd = -1;
		/** Lower bound of token index for the current pending static span (for column/operator lookback). */
		private int staticTokenFloor = 0;
		private boolean inLineElse = false;
		/** Offset of {@code /*%statement*&#47;}, or -1. */
		private int statementOffset = -1;

		ParserState(final Dialect dialect, final String sql, final SqlLexicalSettings settings,
				final List<String> dialectDefaultLiterals,
				final TokenBuffer tokens, final SqlNode root) {
			this.sql = sql;
			this.settings = settings;
			this.dialect = dialect;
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
				currentContainer().addChildNode(part);
			}
			setCurrentStaticRange(-1, -1);
		}

		private void addDirectiveNode(final Node node, final int nextTokenFloor) {
			flushStatic();
			node.setSourceSql(sql);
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
				ifNode.addElseIfNode(branch);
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

			// 4. Removed spellings of the % directives
			rejectRemovedDirective(index, start, end, bodyStart, bodyEnd);

			// 5. # or $ text output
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
					ifNode.addElseIfNode(branch);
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
			int nameEnd = nameStart;
			while (nameEnd < bodyEnd && isIdentPart(sql.charAt(nameEnd))) {
				nameEnd++;
			}
			final String body = sql.substring(nameEnd, bodyEnd).trim();
			if (nameEnd == bodyEnd || isWhitespace(sql.charAt(nameEnd))) {
				switch (sql.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT)) {
				case "count":
					requireNoOptions(body, start, end);
					// Preserve /*%count*/ for CountSqlConverter.
					appendStatic(start, end);
					return index + 1;
				case "param":
					return handleParam(index, start, end, body);
				case "in":
					return handleStream(index, start, end, body, new InputStreamNode());
				case "out":
					return handleStream(index, start, end, body, new OutputStreamNode());
				case "values":
					requireNoOptions(body, start, end);
					return handleValues(index, start, end);
				case "rows":
					return addCommentNode(parseRows(start, body), index, start, end, body);
				case "row":
					return addCommentNode(parseRow(start, body), index, start, end, body);
				case "statement":
					return addCommentNode(parseStatement(start, body), index, start, end, body);
				default:
					break;
				}
			}
			throw parseError("Unknown % directive: " + sql.substring(start, end)
					+ ". Use count, param, in, out, values, rows, row or statement", start, -1);
		}

		private void requireNoOptions(final String body, final int start, final int end) {
			if (!body.isEmpty()) {
				throw parseError("Unexpected text in " + sql.substring(start, end), start, -1);
			}
		}

		private int addCommentNode(final CommentNode node, final int index, final int start, final int end,
				final String expression) {
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			node.setExpression(expression);
			addDirectiveNode(node, index + 1);
			return index + 1;
		}

		private int handleParam(final int index, final int start, final int end, final String body) {
			final List<String> parts = splitTopLevelSemicolons(body);
			final String name = parts.get(0).trim();
			if (!isSingleVariableIdentifier(name)) {
				throw parseError("Expected a parameter name, as in /*%param name;type=INT*/: "
						+ sql.substring(start, end), start, -1);
			}
			final String type = parseOptions(parts, 1, start, "type").get("type");
			if (type != null) {
				parseDataType(type, start);
			}
			final ParameterMarkerNode node = new ParameterMarkerNode();
			node.setParameterDefinition(new ParameterDefinition(name, type));
			return addCommentNode(node, index, start, end, name);
		}

		private int handleStream(final int index, final int start, final int end, final String body,
				final CommentNode node) {
			if (body.isEmpty()) {
				throw parseError("Missing expression in " + sql.substring(start, end), start, -1);
			}
			validateMvelExpression(body, start);
			return addCommentNode(node, index, start, end, body);
		}

		private int handleValues(final int index, final int start, final int end) {
			final int next = skipWs(index + 1);
			if (next >= tokens.size() || !tokens.matchesKeyword(next, "VALUES")) {
				throw parseError("/*%values*/ must be followed by VALUES", start, -1);
			}
			final ValuesBindVariableNode node = new ValuesBindVariableNode();
			node.setIndex(start);
			node.setMatchText(sql.substring(start, tokens.end(next)));
			node.setSql(node.getMatchText());
			node.setExpression(tokens.text(next));
			addDirectiveNode(node, next + 1);
			stack.push(new BlockFrame(node, start));
			return next + 1;
		}

		/**
		 * Reads {@code key=value} options in any order. Unknown and repeated keys are
		 * errors.
		 */
		private Map<String, String> parseOptions(final List<String> parts, final int from, final int start,
				final String... keys) {
			final Map<String, String> result = new HashMap<>();
			for (int i = from; i < parts.size(); i++) {
				final String part = parts.get(i).trim();
				if (part.isEmpty()) {
					continue;
				}
				final int eq = part.indexOf('=');
				if (eq <= 0 || eq == part.length() - 1) {
					throw parseError("Invalid option '" + part + "'. Write key=value", start, -1);
				}
				final String name = part.substring(0, eq).trim();
				String key = null;
				for (final String candidate : keys) {
					if (candidate.equalsIgnoreCase(name)) {
						key = candidate;
					}
				}
				if (key == null) {
					throw parseError("Unknown option '" + name + "'. Use " + String.join(", ", keys), start, -1);
				}
				if (result.put(key, part.substring(eq + 1).trim()) != null) {
					throw parseError("Duplicate option '" + name + "'", start, -1);
				}
			}
			return result;
		}

		/** Reads a type name with any number of trailing brackets, as in VARCHAR[]. */
		private DataType parseDataType(final String value, final int start) {
			try {
				return DataType.valueOf(value.substring(0, value.length() - 2 * arrayDimension(value)));
			} catch (final IllegalArgumentException e) {
				throw parseError("Invalid data type '" + value + "'", start, -1, e);
			}
		}

		private static int arrayDimension(final String value) {
			int result = 0;
			for (int end = value.length(); value.startsWith("[]", end - 2); end -= 2) {
				result++;
			}
			return result;
		}

		private void requireArraySupport(final DataType dataType, final int arrayDimension, final String type,
				final int start) {
			if (arrayDimension > 0 && dialect != null && dialect
					.getJdbcArrayElementType(BindValues.arrayColumn("array", dataType, arrayDimension)) == null) {
				throw parseError(dialect.getProductName() + " does not support the array type " + type
						+ ". For a list of values, write IN /*name*/(0)", start, -1);
			}
		}

		private RowsEqualsBindVariableNode parseRows(final int start, final String body) {
			final Map<String, String> options = parseOptions(splitTopLevelSemicolons(body), 0, start, "target",
					"keyType", "prefix", "columns", "mapping");
			final RowsEqualsBindVariableNode node = new RowsEqualsBindVariableNode();
			node.setTarget(parseTarget(options, start));
			node.setKeyType(parseKeyType(options, start));
			node.setPrefix(options.get("prefix"));
			if (options.containsKey("columns")) {
				node.setColumns(parseNames(options.get("columns"), "columns=(A,B)", start));
			}
			if (options.containsKey("mapping")) {
				final Map<String, String> mapping = CommonUtils.upperMap();
				for (final String entry : parseNames(options.get("mapping"), "mapping=(A->B,C->D)", start)) {
					final int arrow = entry.indexOf("->");
					final String from = arrow < 0 ? "" : entry.substring(0, arrow).trim();
					final String to = arrow < 0 ? "" : entry.substring(arrow + 2).trim();
					if (from.isEmpty() || to.isEmpty()) {
						throw parseError("Invalid mapping '" + entry + "'. Write mapping=(A->B,C->D)", start, -1);
					}
					mapping.put(from, to);
				}
				node.setMapping(mapping);
			}
			return node;
		}

		private RowComparisonOperatorBindVariableNode parseRow(final int start, final String body) {
			final List<String> parts = splitTopLevelSemicolons(body);
			final RowComparisonOperator operator = RowComparisonOperator.parse(parts.get(0).trim());
			if (operator == null) {
				throw parseError("/*%row*/ needs a comparison operator first, as in /*%row >;columns=(A)*/. "
						+ "Use =, <, <=, > or >=", start, -1);
			}
			final Map<String, String> options = parseOptions(parts, 1, start, "target", "keyType", "prefix",
					"columns");
			final RowComparisonOperatorBindVariableNode node = new RowComparisonOperatorBindVariableNode();
			node.setRowComparisonOperator(operator);
			node.setTarget(parseTarget(options, start));
			node.setKeyType(parseKeyType(options, start));
			node.setPrefix(options.get("prefix"));
			if (options.containsKey("columns")) {
				node.setColumns(new LinkedHashSet<>(parseNames(options.get("columns"), "columns=(A,B)", start)));
			}
			return node;
		}

		private String parseTarget(final Map<String, String> options, final int start) {
			final String target = options.get("target");
			if (target != null && !"ROOT".equalsIgnoreCase(target) && !"PARENT".equalsIgnoreCase(target)) {
				throw parseError("Invalid target '" + target + "'. Use ROOT or PARENT", start, -1);
			}
			return target;
		}

		private ColumnSelectionStrategy parseKeyType(final Map<String, String> options, final int start) {
			final String text = options.get("keyType");
			final ColumnSelectionStrategy keyType = ColumnSelectionStrategy.parse(text);
			if (text != null && keyType == null) {
				throw parseError("Invalid keyType '" + text + "'", start, -1);
			}
			return keyType;
		}

		private List<String> parseNames(final String value, final String usage, final int start) {
			final List<String> names = new ArrayList<>();
			if (value.startsWith("(") && value.endsWith(")")) {
				for (final String name : value.substring(1, value.length() - 1).split(",", -1)) {
					names.add(name.trim());
				}
			}
			if (names.isEmpty() || names.contains("")) {
				throw parseError("Invalid value '" + value + "'. Write " + usage, start, -1);
			}
			return names;
		}

		private StatementNode parseStatement(final int start, final String body) {
			if (!stack.isEmpty()) {
				throw parseError("/*%statement*/ is not allowed inside " + stack.peek().block.getMatchText(), start,
						stack.peek().openerOffset);
			}
			if (statementOffset >= 0) {
				throw parseError("/*%statement*/ is allowed once for each statement", start, statementOffset);
			}
			statementOffset = start;
			final Map<String, String> options = parseOptions(splitTopLevelSemicolons(body), 0, start,
					"generatedKeys", "fetchSize", "fetchDirection", "resultSetType", "resultSetConcurrency",
					"resultSetHoldability");
			if (options.isEmpty()) {
				throw parseError("/*%statement*/ needs an option, as in /*%statement generatedKeys=true*/", start, -1);
			}
			final StatementNode node = new StatementNode();
			final String keys = options.get("generatedKeys");
			if (keys != null) {
				if (!"true".equalsIgnoreCase(keys) && !"false".equalsIgnoreCase(keys)) {
					throw parseError("Invalid generatedKeys '" + keys + "'. Use true or false", start, -1);
				}
				node.setGeneratedKey("true".equalsIgnoreCase(keys) ? GeneratedKey.RETURN_GENERATED_KEYS
						: GeneratedKey.NO_GENERATED_KEYS);
			}
			final String fetchSize = options.get("fetchSize");
			if (fetchSize != null) {
				try {
					node.setFetchSize(Integer.valueOf(fetchSize));
				} catch (final NumberFormatException e) {
					throw parseError("Invalid fetchSize '" + fetchSize + "'", start, -1, e);
				}
			}
			node.setFetchDirection(parseEnum(FetchDirection.class, options, "fetchDirection", start));
			node.setResultSetType(parseEnum(ResultSetType.class, options, "resultSetType", start));
			node.setResultSetConcurrency(
					parseEnum(ResultSetConcurrency.class, options, "resultSetConcurrency", start));
			node.setResultSetHoldability(
					parseEnum(ResultSetHoldability.class, options, "resultSetHoldability", start));
			if (keys != null && (node.getResultSetType() != null || node.getResultSetConcurrency() != null
					|| node.getResultSetHoldability() != null)) {
				throw parseError("JDBC cannot combine generatedKeys with resultSetType, resultSetConcurrency or "
						+ "resultSetHoldability", start, -1);
			}
			return node;
		}

		private <E extends Enum<E>> E parseEnum(final Class<E> type, final Map<String, String> options,
				final String key, final int start) {
			final String value = options.get(key);
			if (value == null) {
				return null;
			}
			final List<String> names = new ArrayList<>();
			for (final E constant : type.getEnumConstants()) {
				if (constant.name().equalsIgnoreCase(value)) {
					return constant;
				}
				names.add(constant.name());
			}
			throw parseError("Invalid " + key + " '" + value + "'. Use " + String.join(", ", names), start, -1);
		}

		/** Directives of earlier versions fail with their new form instead of becoming comments. */
		private void rejectRemovedDirective(final int index, final int start, final int end, final int bodyStart,
				final int bodyEnd) {
			final String body = sql.substring(bodyStart, bodyEnd).trim();
			String replacement = null;
			if ("VALUES".equalsIgnoreCase(body)) {
				final int next = skipWs(index + 1);
				if (next < tokens.size() && tokens.matchesKeyword(next, "VALUES")) {
					replacement = "/*%values*/";
				}
			} else if (REMOVED_ROWS.matcher(body).lookingAt()) {
				replacement = "/*%rows target=ROOT;prefix=c.*/";
			} else if (REMOVED_ROW.matcher(body).lookingAt()) {
				replacement = "/*%row >;columns=(A)*/";
			} else if (REMOVED_QUERY.matcher(body).lookingAt()) {
				replacement = "/*%statement generatedKeys=true;fetchSize=10*/";
			} else if (body.startsWith("@")) {
				if (body.length() > 2 && body.endsWith("@")) {
					replacement = "/*%param name;type=INT*/";
				} else if (REMOVED_STREAM.matcher(body).lookingAt()) {
					replacement = body.startsWith("@in") ? "/*%in expr*/" : "/*%out expr*/";
				}
			}
			if (replacement != null) {
				throw parseError(sql.substring(start, end) + " is no longer supported. Write " + replacement, start,
						-1);
			}
		}

		/** Sets the expression and the single required mode of a text output. */
		private void setOutput(final OutputVariableNode node, final int start, final int end, final int exprStart,
				final int exprEnd) {
			final String text = sql.substring(start, end);
			final List<String> parts = splitTopLevelSemicolons(sql.substring(exprStart, exprEnd));
			final String expression = parts.get(0).trim();
			if (expression.isEmpty()) {
				throw parseError("Missing expression in " + text, start, -1);
			}
			if (parts.size() != 2) {
				throw parseError((parts.size() < 2 ? "Missing output mode in " : "Use one output mode in ") + text
						+ ". Use one of " + OutputMode.spellings() + ", as in /*" + sql.charAt(start + 2) + expression
						+ ";identifier*/", start, -1);
			}
			final OutputMode mode = OutputMode.parse(parts.get(1).trim());
			if (mode == null) {
				throw parseError("Unknown output mode '" + parts.get(1).trim() + "' in " + text + ". Use one of "
						+ OutputMode.spellings(), start, -1);
			}
			validateMvelExpression(expression, start);
			node.setExpression(expression);
			node.setOutputMode(mode);
		}

		private int handleOutputVariable(final int index, final int start, final int end,
				final int exprStart, final int exprEnd) {
			final OutputVariableNode node = new OutputVariableNode();
			setOutput(node, start, end, exprStart, exprEnd);
			node.setIndex(start);
			node.setMatchText(sql.substring(start, end));
			node.setSql(node.getMatchText());
			addDirectiveNode(node, index + 1);
			return index + 1;
		}

		private int handleReplaceVariable(final int index, final int start, final int end,
				final int exprStart, final int exprEnd) {
			if (MODEL_REFERENCE.matcher(sql.substring(exprStart, exprEnd)).lookingAt()) {
				throw parseError(sql.substring(start, end)
						+ " is a Transform model reference, which is resolved before the SQL is parsed. "
						+ "It cannot be used here", start, -1);
			}
			final ReplaceVariableNode node = new ReplaceVariableNode();
			setOutput(node, start, end, exprStart, exprEnd);
			final int sampleStart = skipSameLineHorizontalWhitespace(index + 1);
			final int next = sampleStart < 0 || sampleStart >= tokens.size() ? -1
					: findOutputSampleEnd(sampleStart, node.getOutputMode());
			if (next < 0) {
				throw parseError(sql.substring(start, end) + " needs a sample of mode "
						+ node.getOutputMode().getText() + " on the same line. Without a sample, write /*#"
						+ node.getExpression() + ";" + node.getOutputMode().getText() + "*/", start, -1);
			}
			node.setIndex(start);
			node.setMatchText(sql.substring(start, tokens.end(next - 1)));
			node.setSql(node.getMatchText());
			addDirectiveNode(node, next);
			return next;
		}

		/** @return the index after the last token of the sample, or -1 */
		private int findOutputSampleEnd(final int index, final OutputMode mode) {
			if (tokens.kind(index) == Kind.WORD
					&& CLAUSE_KEYWORDS.contains(tokens.text(index).toUpperCase(Locale.ROOT))) {
				// The sample was left out, and the next clause follows.
				return -1;
			}
			switch (mode) {
			case IDENTIFIER:
				return OutputValues.isIdentifier(tokens, index) ? index + 1 : -1;
			case ORDER_BY:
				final int end = OutputValues.findOrderByEnd(tokens, index, true);
				if (end < 0) {
					return -1;
				}
				return end;
			case LITERAL:
				final SampleMatch literal = tokens.isSymbol(index, '?') ? null : tryMatchSample(index);
				return literal == null || literal.isList ? -1 : literal.lastTokenIndex + 1;
			default:
				final int path = OutputValues.findPathEnd(tokens, index);
				if (path > index + 1) {
					return path;
				}
				final SampleMatch sample = tryMatchSample(index);
				return sample != null ? sample.lastTokenIndex + 1 : path;
			}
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

			// Only a list can be repeated, so only a list needs the predicate before it.
			final InPredicate lookback = sample.isList ? lookbackInPredicate(index) : null;
			final int matchStart;
			if (lookback != null) {
				// Trim the captured predicate from the pending static SQL.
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
			final CommentNode node;
			if (sample.isList) {
				final BindVariableArrayNode arrayNode = new BindVariableArrayNode();
				arrayNode.setMatchText(sql.substring(matchStart, matchEnd));
				arrayNode.setSql(arrayNode.getMatchText());
				arrayNode.setBindConfig(parsed.expression, parsed.dataType, parsed.arrayDimension,
						parsed.direction);
				arrayNode.setParameterDefinition(new ParameterDefinition(parsed.expression));
				if (lookback != null) {
					arrayNode.setPredicate(sql.substring(lookback.columnStart, start), lookback.negated);
				}
				node = arrayNode;
			} else {
				final BindVariableNode scalarNode = new BindVariableNode();
				scalarNode.setMatchText(sql.substring(matchStart, matchEnd));
				scalarNode.setSql(scalarNode.getMatchText());
				scalarNode.setBindConfig(parsed.expression, parsed.dataType, parsed.arrayDimension,
						parsed.direction);
				scalarNode.setParameterDefinition(new ParameterDefinition(parsed.expression));
				node = scalarNode;
			}
			node.setIndex(matchStart);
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

		/** A column followed by IN or NOT IN directly before a list bind. */
		private record InPredicate(int columnStart, boolean negated) {
		}

		private InPredicate lookbackInPredicate(final int commentTokenIndex) {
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

			if (!tokens.matchesKeyword(idx, "IN")) {
				return null;
			}
			int beforeOp = idx - 1;
			while (beforeOp >= staticTokenFloor && tokens.kind(beforeOp) == Kind.WHITESPACE) {
				beforeOp--;
			}
			final boolean negated = beforeOp >= staticTokenFloor && tokens.start(beforeOp) >= sStart
					&& tokens.matchesKeyword(beforeOp, "NOT");
			if (negated) {
				beforeOp--;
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
			return new InPredicate(columnStart, negated);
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

		private record ParsedBindExpr(String expression, DataType dataType, int arrayDimension,
				ParameterDirection direction) {
		}

		private ParsedBindExpr parseBindExpressionAndOptions(final String rawBody, final int commentStart) {
			final List<String> parts = splitTopLevelSemicolons(rawBody);
			final String expr = parts.get(0).trim();
			if (expr.isEmpty()) {
				throw parseError("Empty bind expression", commentStart, -1);
			}
			validateMvelExpression(expr, commentStart);
			DataType dataType = null;
			int arrayDimension = 0;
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
					dataType = parseDataType(val, commentStart);
					arrayDimension = arrayDimension(val);
					requireArraySupport(dataType, arrayDimension, val, commentStart);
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
			return new ParsedBindExpr(expr, dataType, arrayDimension, direction);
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
}
