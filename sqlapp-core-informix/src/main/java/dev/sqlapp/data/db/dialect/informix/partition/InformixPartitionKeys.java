/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.informix.metadata.InformixTableReader;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;

/**
 * Recognizes Informix {@code FRAGMENT BY EXPRESSION} range partition keys
 * supported by partition maintenance ({@code DATE} and
 * {@code DATETIME YEAR TO ...} single-column keys), parses
 * {@code sysfragments.exprtext} half-open range predicates, and formats
 * locale-independent Informix SQL literals.
 */
public final class InformixPartitionKeys {

	/** {@code MDY(month, day, year)} locale-independent Informix date literal. */
	private static final Pattern MDY_PATTERN = Pattern
			.compile("^MDY\\s*\\(\\s*(\\d{1,2})\\s*,\\s*(\\d{1,2})\\s*,\\s*(\\d{4})\\s*\\)$", Pattern.CASE_INSENSITIVE);

	/** {@code DATE('...')} or {@code DATE ("...")} literal. */
	private static final Pattern DATE_FUNC_PATTERN = Pattern.compile("^DATE\\s*\\(\\s*'([^']+)'\\s*\\)$",
			Pattern.CASE_INSENSITIVE);

	/** {@code '...'::DATE} cast literal. */
	private static final Pattern DATE_CAST_PATTERN = Pattern.compile("^'([^']+)'\\s*::\\s*DATE$",
			Pattern.CASE_INSENSITIVE);

	/**
	 * {@code DATETIME(YYYY-MM-DD[ HH[:MM[:SS[.FFFFF]]]]) YEAR TO ...} literal.
	 */
	private static final Pattern DATETIME_LITERAL_PATTERN = Pattern.compile(
			"^DATETIME\\s*\\(\\s*(\\d{4}-\\d{2}-\\d{2})(?:\\s+(\\d{2})(?::(\\d{2})(?::(\\d{2})(?:\\.(\\d{1,5}))?)?)?)?\\s*\\)\\s+YEAR\\s+TO\\s+(DAY|HOUR|MINUTE|SECOND|FRACTION(?:\\s*\\(\\s*[1-5]\\s*\\))?)$",
			Pattern.CASE_INSENSITIVE);

	/** {@code '...'::DATETIME YEAR TO ...} cast literal. */
	private static final Pattern DATETIME_CAST_PATTERN = Pattern.compile(
			"^'([^']+)'\\s*::\\s*DATETIME\\s+YEAR\\s+TO\\s+(?:DAY|HOUR|MINUTE|SECOND|FRACTION(?:\\s*\\(\\s*[1-5]\\s*\\))?)$",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern ISO_DATE_PATTERN = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$");

	private static final Pattern US_DATE_PATTERN = Pattern.compile("^(\\d{1,2})/(\\d{1,2})/(\\d{4})$");

	private static final Pattern ISO_DATETIME_PATTERN = Pattern
			.compile("^(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2})(?::(\\d{2})(?::(\\d{2})(?:\\.(\\d{1,5}))?)?)?)?$");

	private static final Pattern QUALIFIER_PATTERN = Pattern.compile(
			"^DATETIME\\s+YEAR\\s+TO\\s+(DAY|HOUR|MINUTE|SECOND|FRACTION(?:\\s*\\(\\s*([1-5])\\s*\\))?)$",
			Pattern.CASE_INSENSITIVE);

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT);
	private static final DateTimeFormatter HOUR_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH", Locale.ROOT);
	private static final DateTimeFormatter MINUTE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
	private static final DateTimeFormatter SECOND_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",
			Locale.ROOT);

	private InformixPartitionKeys() {
	}

	/**
	 * Informix {@code DATETIME YEAR TO ...} qualifier precision.
	 */
	public enum DateTimeQualifier {
		YEAR_TO_DAY("YEAR TO DAY", 0), YEAR_TO_HOUR("YEAR TO HOUR", 0), YEAR_TO_MINUTE("YEAR TO MINUTE", 0),
		YEAR_TO_SECOND("YEAR TO SECOND", 0), YEAR_TO_FRACTION_1("YEAR TO FRACTION(1)", 1),
		YEAR_TO_FRACTION_2("YEAR TO FRACTION(2)", 2), YEAR_TO_FRACTION_3("YEAR TO FRACTION(3)", 3),
		YEAR_TO_FRACTION_4("YEAR TO FRACTION(4)", 4), YEAR_TO_FRACTION_5("YEAR TO FRACTION(5)", 5);

		private final String sql;
		private final int fractionDigits;

		DateTimeQualifier(String sql, int fractionDigits) {
			this.sql = sql;
			this.fractionDigits = fractionDigits;
		}

		public String sql() {
			return sql;
		}

		public int fractionDigits() {
			return fractionDigits;
		}

		public String formatLiteral(LocalDateTime dt) {
			return switch (this) {
			case YEAR_TO_DAY -> {
				if (dt.getHour() != 0 || dt.getMinute() != 0 || dt.getSecond() != 0 || dt.getNano() != 0) {
					throw new IllegalArgumentException("DATETIME YEAR TO DAY cannot represent sub-day boundary: " + dt);
				}
				yield "DATETIME(" + DATE_FORMAT.format(dt) + ") " + sql;
			}
			case YEAR_TO_HOUR -> {
				if (dt.getMinute() != 0 || dt.getSecond() != 0 || dt.getNano() != 0) {
					throw new IllegalArgumentException(
							"DATETIME YEAR TO HOUR cannot represent sub-hour boundary: " + dt);
				}
				yield "DATETIME(" + HOUR_FORMAT.format(dt) + ") " + sql;
			}
			case YEAR_TO_MINUTE -> {
				if (dt.getSecond() != 0 || dt.getNano() != 0) {
					throw new IllegalArgumentException(
							"DATETIME YEAR TO MINUTE cannot represent sub-minute boundary: " + dt);
				}
				yield "DATETIME(" + MINUTE_FORMAT.format(dt) + ") " + sql;
			}
			case YEAR_TO_SECOND -> {
				if (dt.getNano() != 0) {
					throw new IllegalArgumentException(
							"DATETIME YEAR TO SECOND cannot represent fractional boundary: " + dt);
				}
				yield "DATETIME(" + SECOND_FORMAT.format(dt) + ") " + sql;
			}
			case YEAR_TO_FRACTION_1, YEAR_TO_FRACTION_2, YEAR_TO_FRACTION_3, YEAR_TO_FRACTION_4, YEAR_TO_FRACTION_5 -> {
				String frac = String.format(Locale.ROOT, "%09d", dt.getNano()).substring(0, fractionDigits);
				yield "DATETIME(" + SECOND_FORMAT.format(dt) + "." + frac + ") " + sql;
			}
			};
		}

		public static DateTimeQualifier fromColumn(Column column) {
			String typeName = column == null ? null : column.getDataTypeName();
			if (typeName != null) {
				Matcher m = QUALIFIER_PATTERN.matcher(typeName.trim().replaceAll("\\s+", " "));
				if (m.matches()) {
					String end = m.group(1).toUpperCase(Locale.ROOT);
					if (end.equals("DAY")) {
						return YEAR_TO_DAY;
					}
					if (end.equals("HOUR")) {
						return YEAR_TO_HOUR;
					}
					if (end.equals("MINUTE")) {
						return YEAR_TO_MINUTE;
					}
					if (end.equals("SECOND")) {
						return YEAR_TO_SECOND;
					}
					if (end.startsWith("FRACTION")) {
						String digits = m.group(2);
						int scale = digits != null ? Integer.parseInt(digits)
								: (column.getScale() != null && column.getScale() >= 1 && column.getScale() <= 5
										? column.getScale()
										: 3);
						return switch (scale) {
						case 1 -> YEAR_TO_FRACTION_1;
						case 2 -> YEAR_TO_FRACTION_2;
						case 3 -> YEAR_TO_FRACTION_3;
						case 4 -> YEAR_TO_FRACTION_4;
						default -> YEAR_TO_FRACTION_5;
						};
					}
				}
			}
			if (column != null && column.getDataType() == DataType.TIMESTAMP) {
				return YEAR_TO_FRACTION_5;
			}
			return YEAR_TO_SECOND;
		}
	}

	/**
	 * Recognized single-column key of an Informix {@code FRAGMENT BY EXPRESSION}
	 * range-partitioned table.
	 *
	 * @param kind       supported key type
	 * @param columnName partition key column name
	 * @param qualifier  DATETIME qualifier when {@code kind == DATETIME}, else
	 *                   {@code null}
	 */
	public record Key(Kind kind, String columnName, DateTimeQualifier qualifier) {

		public enum Kind {
			DATE, DATETIME
		}

		/**
		 * Formats a typed bound value as a locale-independent Informix SQL literal.
		 * {@code DATE} uses {@code MDY(m, d, y)} so it never depends on {@code DBDATE};
		 * {@code DATETIME} uses {@code DATETIME(...) YEAR TO ...}.
		 *
		 * @param value {@link LocalDate} or {@link LocalDateTime}
		 * @return Informix SQL literal expression
		 */
		public String toSql(Object value) {
			if (value == null) {
				throw new IllegalArgumentException("Partition bound value is null");
			}
			return switch (kind) {
			case DATE -> {
				LocalDate date = value instanceof LocalDate d ? d
						: value instanceof LocalDateTime dt ? dt.toLocalDate() : null;
				if (date == null) {
					throw new IllegalArgumentException("Expected LocalDate for DATE key: " + value);
				}
				yield "MDY(" + date.getMonthValue() + ", " + date.getDayOfMonth() + ", " + date.getYear() + ")";
			}
			case DATETIME -> {
				LocalDateTime dt = value instanceof LocalDateTime ldt ? ldt
						: value instanceof LocalDate d ? d.atStartOfDay() : null;
				if (dt == null) {
					throw new IllegalArgumentException("Expected LocalDateTime for DATETIME key: " + value);
				}
				DateTimeQualifier q = qualifier != null ? qualifier : DateTimeQualifier.YEAR_TO_SECOND;
				yield q.formatLiteral(dt);
			}
			};
		}

		/**
		 * Parses a single-column Informix fragment expression into a
		 * {@link PartitionBound}. Only standard half-open range predicates
		 * ({@code col >= low AND col < high}, {@code col < high}, {@code col >= low})
		 * and {@code REMAINDER} are accepted; anything else returns
		 * {@link PartitionBound#unknown(String)}.
		 *
		 * @param expr raw {@code sysfragments.exprtext}
		 * @return parsed bound
		 */
		public PartitionBound parseBound(String expr) {
			if (expr == null || expr.isBlank()) {
				return PartitionBound.unknown(expr);
			}
			String stripped = stripOuterParens(expr.trim());
			if ("REMAINDER".equalsIgnoreCase(stripped)) {
				return PartitionBound.defaultBound(expr.trim());
			}
			List<String> conjuncts = splitTopLevelAnd(stripped);
			if (conjuncts == null || conjuncts.isEmpty() || conjuncts.size() > 2) {
				return PartitionBound.unknown(expr);
			}
			PartitionBoundValue lower = null;
			PartitionBoundValue upper = null;
			for (String term : conjuncts) {
				Comparison cmp = parseComparison(term);
				if (cmp == null || !cmp.column.equalsIgnoreCase(columnName)) {
					return PartitionBound.unknown(expr);
				}
				String literal;
				try {
					literal = toIsoLiteral(cmp.literalExpr);
				} catch (IllegalArgumentException e) {
					return PartitionBound.unknown(expr);
				}
				if (">=".equals(cmp.operator)) {
					if (lower != null) {
						return PartitionBound.unknown(expr);
					}
					lower = PartitionBoundValue.of(literal);
				} else if ("<".equals(cmp.operator)) {
					if (upper != null) {
						return PartitionBound.unknown(expr);
					}
					upper = PartitionBoundValue.of(literal);
				} else {
					// Reject exclusive lower (>) or inclusive upper (<=) rather than guessing.
					return PartitionBound.unknown(expr);
				}
			}
			PartitionBoundValue resolvedLower = lower != null ? lower : PartitionBoundValue.minValue();
			PartitionBoundValue resolvedUpper = upper != null ? upper : PartitionBoundValue.maxValue();
			return PartitionBound.range(List.of(resolvedLower), List.of(resolvedUpper), expr.trim());
		}

		String toIsoLiteral(String literalExpr) {
			String s = stripOuterParens(literalExpr.trim());
			return switch (kind) {
			case DATE -> parseDateLiteral(s);
			case DATETIME -> parseDateTimeLiteral(s);
			};
		}
	}

	/**
	 * Resolves a single-column RANGE partition key for initializing an ordinary
	 * Informix table with {@code ALTER FRAGMENT ON TABLE ... INIT FRAGMENT BY EXPRESSION}.
	 *
	 * @param table      ordinary table
	 * @param columnName partition key column name
	 * @return recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the column is missing or
	 *                                              has an unsupported type
	 */
	public static Key forInitialization(Table table, String columnName) {
		if (table == null || columnName == null || columnName.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("partitionBy column is required");
		}
		Column column = table.getColumns().get(columnName);
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("partition key column not found: " + columnName);
		}
		DataType type = column.getDataType();
		if (type == DataType.DATE) {
			return new Key(Key.Kind.DATE, column.getName(), null);
		}
		if (type == DataType.DATETIME || type == DataType.TIMESTAMP) {
			String typeName = column.getDataTypeName();
			if (typeName != null && typeName.toUpperCase(Locale.ROOT).startsWith("DATETIME")
					&& !QUALIFIER_PATTERN.matcher(typeName.trim().replaceAll("\\s+", " ")).matches()) {
				throw new PartitionKey.UnsupportedKeyException(
						"unsupported Informix DATETIME qualifier on column " + column.getName() + ": " + typeName);
			}
			return new Key(Key.Kind.DATETIME, column.getName(), DateTimeQualifier.fromColumn(column));
		}
		throw new PartitionKey.UnsupportedKeyException(
				"unsupported Informix partition key type " + type + " on column " + column.getName());
	}

	/**
	 * Recognizes the partition key of {@code parent}.
	 *
	 * @param parent partitioned table
	 * @return recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the table or key is not
	 *                                              supported
	 */
	public static Key recognize(Table parent) {
		Partitioning partitioning = parent == null ? null : parent.getPartitioning();
		if (partitioning == null) {
			throw new PartitionKey.UnsupportedKeyException("table is not partitioned");
		}
		String strategy = partitioning.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_STRATEGY);
		if (strategy != null && !"E".equalsIgnoreCase(strategy)) {
			throw new PartitionKey.UnsupportedKeyException(
					"only FRAGMENT BY EXPRESSION is supported for Informix partition maintenance: strategy="
							+ strategy);
		}
		if (partitioning.getPartitioningType() != PartitioningType.Range) {
			throw new PartitionKey.UnsupportedKeyException(
					"only RANGE partitioning is supported: " + partitioning.getPartitioningType());
		}
		List<ReferenceColumn> keyCols = partitioning.getPartitioningColumns();
		if (keyCols.size() != 1) {
			throw new PartitionKey.UnsupportedKeyException(
					"partition maintenance requires a single key column (found " + keyCols.size() + ")");
		}
		ReferenceColumn ref = keyCols.get(0);
		if (ref.isExpression()) {
			throw new PartitionKey.UnsupportedKeyException(
					"expression partition keys are not supported on Informix: " + ref.getExpression());
		}
		Column column = parent.getColumns().get(ref.getName());
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("partition key column not found: " + ref.getName());
		}
		DataType type = column.getDataType();
		if (type == DataType.DATE) {
			return new Key(Key.Kind.DATE, column.getName(), null);
		}
		if (type == DataType.DATETIME || type == DataType.TIMESTAMP) {
			String typeName = column.getDataTypeName();
			if (typeName != null && typeName.toUpperCase(Locale.ROOT).startsWith("DATETIME")
					&& !QUALIFIER_PATTERN.matcher(typeName.trim().replaceAll("\\s+", " ")).matches()) {
				throw new PartitionKey.UnsupportedKeyException(
						"unsupported Informix DATETIME qualifier on column " + column.getName() + ": " + typeName);
			}
			return new Key(Key.Kind.DATETIME, column.getName(), DateTimeQualifier.fromColumn(column));
		}
		throw new PartitionKey.UnsupportedKeyException(
				"unsupported Informix partition key type " + type + " on column " + column.getName());
	}

	/**
	 * Infers the single range key column from a {@code FRAGMENT BY EXPRESSION}
	 * table's fragment predicates, returning the matching {@link Column} when every
	 * non-{@code REMAINDER} fragment references the same single column in a range
	 * comparison ({@code >=}, {@code >}, {@code <}, {@code <=}) and at least one
	 * non-{@code REMAINDER} fragment exists.
	 *
	 * @param table table with columns and expression fragments populated
	 * @return inferred key column, or {@code null} when the expressions are not a
	 *         single-column range partitioning
	 */
	public static Column inferExpressionKeyColumn(Table table) {
		if (table == null || table.getPartitioning() == null) {
			return null;
		}
		Partitioning partitioning = table.getPartitioning();
		String strategy = partitioning.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_STRATEGY);
		if (!"E".equalsIgnoreCase(strategy) || partitioning.getPartitions().isEmpty()) {
			return null;
		}
		String foundColumn = null;
		int rangeFragments = 0;
		for (Partition partition : partitioning.getPartitions()) {
			String expr = partition.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_EXPRESSION);
			if (expr == null || expr.isBlank()) {
				return null;
			}
			String stripped = stripOuterParens(expr.trim());
			if ("REMAINDER".equalsIgnoreCase(stripped)) {
				continue;
			}
			List<String> conjuncts = splitTopLevelAnd(stripped);
			if (conjuncts == null || conjuncts.isEmpty() || conjuncts.size() > 2) {
				return null;
			}
			for (String term : conjuncts) {
				Comparison cmp = parseComparison(term);
				if (cmp == null) {
					return null;
				}
				if (foundColumn == null) {
					foundColumn = cmp.column;
				} else if (!foundColumn.equalsIgnoreCase(cmp.column)) {
					return null;
				}
			}
			rangeFragments++;
		}
		if (rangeFragments == 0 || foundColumn == null) {
			return null;
		}
		Column exact = table.getColumns().get(foundColumn);
		if (exact != null) {
			return exact;
		}
		for (Column col : table.getColumns()) {
			if (foundColumn.equalsIgnoreCase(col.getName())) {
				return col;
			}
		}
		return null;
	}

	/**
	 * @return {@code true} when {@code partition} is an Informix {@code REMAINDER}
	 *         fragment
	 */
	public static boolean isRemainder(Partition partition) {
		if (partition == null) {
			return false;
		}
		String expr = partition.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_EXPRESSION);
		return expr != null && "REMAINDER".equalsIgnoreCase(stripOuterParens(expr.trim()));
	}

	private static String parseDateLiteral(String s) {
		Matcher mdy = MDY_PATTERN.matcher(s);
		if (mdy.matches()) {
			int month = Integer.parseInt(mdy.group(1));
			int day = Integer.parseInt(mdy.group(2));
			int year = Integer.parseInt(mdy.group(3));
			return LocalDate.of(year, month, day).toString();
		}
		Matcher dateFunc = DATE_FUNC_PATTERN.matcher(s);
		if (dateFunc.matches()) {
			return normalizeDateString(dateFunc.group(1).trim());
		}
		Matcher dateCast = DATE_CAST_PATTERN.matcher(s);
		if (dateCast.matches()) {
			return normalizeDateString(dateCast.group(1).trim());
		}
		Matcher dtLit = DATETIME_LITERAL_PATTERN.matcher(s);
		if (dtLit.matches() && "DAY".equalsIgnoreCase(dtLit.group(6))) {
			return LocalDate.parse(dtLit.group(1)).toString();
		}
		if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
			return normalizeDateString(s.substring(1, s.length() - 1).trim());
		}
		throw new IllegalArgumentException("Unrecognized Informix DATE bound: " + s);
	}

	private static String normalizeDateString(String raw) {
		Matcher iso = ISO_DATE_PATTERN.matcher(raw);
		if (iso.matches()) {
			return LocalDate
					.of(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)))
					.toString();
		}
		Matcher us = US_DATE_PATTERN.matcher(raw);
		if (us.matches()) {
			int month = Integer.parseInt(us.group(1));
			int day = Integer.parseInt(us.group(2));
			int year = Integer.parseInt(us.group(3));
			return LocalDate.of(year, month, day).toString();
		}
		throw new IllegalArgumentException("Unrecognized Informix DATE literal: " + raw);
	}

	private static String parseDateTimeLiteral(String s) {
		Matcher dtLit = DATETIME_LITERAL_PATTERN.matcher(s);
		if (dtLit.matches()) {
			return assembleIsoDateTime(dtLit.group(1), dtLit.group(2), dtLit.group(3), dtLit.group(4), dtLit.group(5));
		}
		Matcher dtCast = DATETIME_CAST_PATTERN.matcher(s);
		if (dtCast.matches()) {
			return normalizeDateTimeString(dtCast.group(1).trim());
		}
		if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
			return normalizeDateTimeString(s.substring(1, s.length() - 1).trim());
		}
		throw new IllegalArgumentException("Unrecognized Informix DATETIME bound: " + s);
	}

	private static String normalizeDateTimeString(String raw) {
		Matcher m = ISO_DATETIME_PATTERN.matcher(raw);
		if (!m.matches()) {
			throw new IllegalArgumentException("Unrecognized Informix DATETIME literal: " + raw);
		}
		return assembleIsoDateTime(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5));
	}

	private static String assembleIsoDateTime(String date, String hh, String mm, String ss, String frac) {
		String h = hh != null ? hh : "00";
		String m = mm != null ? mm : "00";
		String s = ss != null ? ss : "00";
		if (frac == null || frac.isEmpty()) {
			return date + " " + h + ":" + m + ":" + s;
		}
		String trimmedFrac = frac.replaceFirst("0+$", "");
		return trimmedFrac.isEmpty() ? date + " " + h + ":" + m + ":" + s
				: date + " " + h + ":" + m + ":" + s + "." + trimmedFrac;
	}

	private record Comparison(String column, String operator, String literalExpr) {
	}

	private static Comparison parseComparison(String rawTerm) {
		String term = stripOuterParens(rawTerm.trim());
		int opPos = -1;
		String op = null;
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		for (int i = 0; i < term.length(); i++) {
			char c = term.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < term.length() && term.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inDouble) {
				if (c == '"') {
					if (i + 1 < term.length() && term.charAt(i + 1) == '"') {
						i++;
					} else {
						inDouble = false;
					}
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '"') {
				inDouble = true;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth < 0) {
					return null;
				}
			} else if (depth == 0) {
				String candidate = null;
				if (c == '>' || c == '<') {
					if (i + 1 < term.length() && term.charAt(i + 1) == '=') {
						candidate = term.substring(i, i + 2);
					} else if (c == '<' && i + 1 < term.length() && term.charAt(i + 1) == '>') {
						return null;
					} else {
						candidate = String.valueOf(c);
					}
				} else if (c == '=' || c == '!') {
					return null;
				}
				if (candidate != null) {
					if (op != null) {
						return null;
					}
					opPos = i;
					op = candidate;
					if (candidate.length() == 2) {
						i++;
					}
				}
			}
		}
		if (op == null || depth != 0 || inSingle || inDouble) {
			return null;
		}
		String lhs = stripOuterParens(term.substring(0, opPos).trim());
		String rhs = stripOuterParens(term.substring(opPos + op.length()).trim());
		if (lhs.isEmpty() || rhs.isEmpty()) {
			return null;
		}
		String leftCol = extractIdentifier(lhs);
		String rightCol = extractIdentifier(rhs);
		if (leftCol != null && rightCol == null) {
			return new Comparison(leftCol, op, rhs);
		}
		if (rightCol != null && leftCol == null) {
			return new Comparison(rightCol, flipOperator(op), lhs);
		}
		return null;
	}

	private static String flipOperator(String op) {
		return switch (op) {
		case "<=" -> ">=";
		case "<" -> ">";
		case ">=" -> "<=";
		case ">" -> "<";
		default -> op;
		};
	}

	private static String extractIdentifier(String text) {
		if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
			String inner = text.substring(1, text.length() - 1);
			// Ensure no unescaped internal quotes
			for (int i = 0; i < inner.length(); i++) {
				if (inner.charAt(i) == '"') {
					if (i + 1 < inner.length() && inner.charAt(i + 1) == '"') {
						i++;
					} else {
						return null;
					}
				}
			}
			String unescaped = inner.replace("\"\"", "\"");
			return unescaped.isEmpty() ? null : unescaped;
		}
		if (text.matches("[A-Za-z_][A-Za-z0-9_$]*")) {
			return text;
		}
		return null;
	}

	static String stripOuterParens(String text) {
		String s = text;
		while (s.length() >= 2 && s.startsWith("(") && s.endsWith(")")) {
			if (!isMatchingOuterParen(s)) {
				break;
			}
			s = s.substring(1, s.length() - 1).trim();
		}
		return s;
	}

	private static boolean isMatchingOuterParen(String s) {
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < s.length() && s.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inDouble) {
				if (c == '"') {
					if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
						i++;
					} else {
						inDouble = false;
					}
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '"') {
				inDouble = true;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth == 0 && i < s.length() - 1) {
					return false;
				}
				if (depth < 0) {
					return false;
				}
			}
		}
		return depth == 0;
	}

	/**
	 * Splits {@code text} on top-level {@code AND} keywords. Returns {@code null}
	 * if a top-level {@code OR} keyword is found or parentheses/quotes are
	 * unbalanced.
	 */
	private static List<String> splitTopLevelAnd(String text) {
		List<String> parts = new ArrayList<>();
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		int start = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < text.length() && text.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inDouble) {
				if (c == '"') {
					if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
						i++;
					} else {
						inDouble = false;
					}
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '"') {
				inDouble = true;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth < 0) {
					return null;
				}
			} else if (depth == 0) {
				if (matchesKeyword(text, i, "AND")) {
					parts.add(text.substring(start, i).trim());
					i += 2;
					start = i + 1;
				} else if (matchesKeyword(text, i, "OR")) {
					return null;
				}
			}
		}
		if (depth != 0 || inSingle || inDouble) {
			return null;
		}
		parts.add(text.substring(start).trim());
		return parts;
	}

	private static boolean matchesKeyword(String text, int index, String keyword) {
		int end = index + keyword.length();
		if (end > text.length()) {
			return false;
		}
		if (!text.regionMatches(true, index, keyword, 0, keyword.length())) {
			return false;
		}
		boolean beforeOk = index == 0 || isWordBoundary(text.charAt(index - 1));
		boolean afterOk = end == text.length() || isWordBoundary(text.charAt(end));
		return beforeOk && afterOk;
	}

	private static boolean isWordBoundary(char c) {
		return Character.isWhitespace(c) || c == '(' || c == ')';
	}
}
