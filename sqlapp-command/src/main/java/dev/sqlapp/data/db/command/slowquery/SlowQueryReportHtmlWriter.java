/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryComparison;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementComparisonStatus;

/**
 * Renders {@link SlowQueryReport} as a self-contained HTML report with escaped
 * text and rankings by total time, mean time and logical reads.
 */
public final class SlowQueryReportHtmlWriter {

	private static final String NOT_AVAILABLE = "not available";

	private SlowQueryReportHtmlWriter() {
	}

	/**
	 * Writes the HTML report to {@code file} in UTF-8, creating parent directories
	 * when needed.
	 */
	public static void write(SlowQueryReport report, File file, int limit) throws IOException {
		write(report, null, null, file, limit);
	}

	/**
	 * Writes the HTML report (with optional comparison section and schema context) to
	 * {@code file} in UTF-8, creating parent directories when needed.
	 */
	public static void write(SlowQueryReport report, SlowQueryComparison comparison, SlowQuerySchemaContext context,
			File file, int limit) throws IOException {
		Path path = file.toPath();
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.writeString(path, toHtml(report, comparison, context, limit), StandardCharsets.UTF_8);
	}

	/**
	 * Renders {@code report} to HTML.
	 */
	public static String toHtml(SlowQueryReport report, int limit) {
		return toHtml(report, null, null, limit);
	}

	/**
	 * Renders {@code report} and optional {@code comparison} and {@code context} to
	 * HTML.
	 */
	public static String toHtml(SlowQueryReport report, SlowQueryComparison comparison,
			SlowQuerySchemaContext context, int limit) {
		int effectiveLimit = Math.max(1, limit);
		StringBuilder sb = new StringBuilder(4096);
		sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\">\n");
		sb.append("<title>Slow Query Report - ").append(escapeHtml(report.databaseProduct())).append("</title>\n");
		sb.append("<style>\n");
		sb.append("body { font-family: system-ui, -apple-system, sans-serif; margin: 24px; color: #1f2937; }\n");
		sb.append("h1, h2 { color: #111827; }\n");
		sb.append(".banner { background: #fef3c7; border: 1px solid #f59e0b; padding: 12px 16px; border-radius: 6px; margin-bottom: 16px; }\n");
		sb.append(".meta { border-collapse: collapse; margin-bottom: 20px; }\n");
		sb.append(".meta th, .meta td { text-align: left; padding: 4px 12px 4px 0; border-bottom: 1px solid #e5e7eb; }\n");
		sb.append("table.ranking { border-collapse: collapse; width: 100%; margin-bottom: 28px; font-size: 13px; }\n");
		sb.append("table.ranking th, table.ranking td { border: 1px solid #d1d5db; padding: 6px 8px; vertical-align: top; }\n");
		sb.append("table.ranking th { background: #f3f4f6; text-align: left; }\n");
		sb.append(".num { text-align: right; white-space: nowrap; }\n");
		sb.append("pre.sql { margin: 0; white-space: pre-wrap; word-break: break-word; font-family: ui-monospace, SFMono-Regular, monospace; font-size: 12px; }\n");
		sb.append(".muted { color: #6b7280; font-style: italic; }\n");
		sb.append("</style>\n</head>\n<body>\n");
		sb.append("<h1>Slow Query Report</h1>\n");

		if (!report.complete()) {
			sb.append("<div class=\"banner\">\n<strong>Incomplete report</strong>\n<ul>\n");
			for (String reason : report.incompleteReasons()) {
				sb.append("<li>").append(escapeHtml(reason)).append("</li>\n");
			}
			sb.append("</ul>\n</div>\n");
		}

		if (report.truncated()) {
			sb.append("<div class=\"banner\">Truncated: kept top ").append(report.statements().size())
					.append(" of ").append(report.totalStatementCount())
					.append(" statements by total time.</div>\n");
		}

		sb.append("<table class=\"meta\">\n");
		appendMetaRow(sb, "Database", report.databaseProduct()
				+ (report.databaseVersion() != null ? " (" + report.databaseVersion() + ")" : ""));
		if (report.databaseIdentity().databaseName() != null) {
			appendMetaRow(sb, "Database Name", report.databaseIdentity().databaseName());
		}
		appendMetaRow(sb, "Source", report.source().name());
		appendMetaRow(sb, "Aggregation", report.aggregation().name());
		appendMetaRow(sb, "Measured Period Start",
				report.periodStart() != null ? report.periodStart().toString() : "unknown");
		appendMetaRow(sb, "Measured Period End", report.periodEnd().toString());
		appendMetaRow(sb, "Reported At", report.reportedAt().toString());
		appendMetaRow(sb, "Page Size",
				report.pageSizeBytes() != null ? report.pageSizeBytes() + " bytes" : NOT_AVAILABLE);
		appendMetaRow(sb, "Statements Reported",
				report.statements().size() + " / " + report.totalStatementCount());
		for (Map.Entry<String, Object> detail : report.sourceDetails().entrySet()) {
			String value = detail.getValue() != null ? detail.getValue().toString() : NOT_AVAILABLE;
			if (report.source() == SlowQuerySource.QUERY_STORE && "queryCaptureMode".equals(detail.getKey())
					&& ("AUTO".equalsIgnoreCase(value) || "CUSTOM".equalsIgnoreCase(value))) {
				value = value + " (infrequent and cheap statements may be omitted by Query Store)";
			}
			appendMetaRow(sb, "Source: " + detail.getKey(), value);
		}
		HiddenStatementsSummary hidden = report.hiddenStatements();
		if (hidden != null) {
			String share = hidden.shareOfTotalTime() != null
					? String.format(Locale.ROOT, "%.2f%%", hidden.shareOfTotalTime() * 100.0)
					: NOT_AVAILABLE;
			appendMetaRow(sb, "Hidden Other-User Statements",
					hidden.count() + " rows, " + formatMs(hidden.totalTimeMs()) + " (" + share + " of total)");
		}
		sb.append("</table>\n");

		if (comparison != null) {
			appendComparisonSection(sb, comparison, effectiveLimit);
		}

		TableSection tables = context != null ? new TableSection(report, context) : null;
		if (report.statements().isEmpty()) {
			sb.append("<p>No statements recorded in the measured period.</p>\n");
		} else {
			List<SlowQueryStatement> byTotal = topN(report.statements(),
					Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
							.thenComparing(Comparator.comparingLong(SlowQueryStatement::executions).reversed()),
					effectiveLimit);
			appendRanking(sb, "Top Statements by Total Time", report, byTotal, tables);

			List<SlowQueryStatement> byMean = topN(report.statements(),
					Comparator.comparingDouble(SlowQueryStatement::meanTimeMs).reversed()
							.thenComparing(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()),
					effectiveLimit);
			appendRanking(sb, "Top Statements by Mean Time", report, byMean, tables);

			// Without reads this would repeat the ranking by total time
			if (report.statements().stream().anyMatch(s -> s.totalLogicalReads() != null)) {
				List<SlowQueryStatement> byReads = topN(report.statements(),
						Comparator.comparingLong((SlowQueryStatement s) -> s.totalLogicalReads() != null
								? s.totalLogicalReads()
								: -1L).reversed()
								.thenComparing(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()),
						effectiveLimit);
				appendRanking(sb, "Top Statements by Logical Reads", report, byReads, tables);
			}
		}

		if (tables != null) {
			tables.append(sb);
		}
		sb.append("</body>\n</html>\n");
		return sb.toString();
	}

	private static void appendMetaRow(StringBuilder sb, String label, String value) {
		sb.append("<tr><th>").append(escapeHtml(label)).append("</th><td>").append(escapeHtml(value))
				.append("</td></tr>\n");
	}

	private static void appendRanking(StringBuilder sb, String heading, SlowQueryReport report,
			List<SlowQueryStatement> rows, TableSection tables) {
		sb.append("<h2>").append(escapeHtml(heading)).append("</h2>\n");
		sb.append("<table class=\"ranking\">\n<thead><tr>");
		sb.append("<th>#</th><th>Identifier</th><th>Executions</th>");
		sb.append("<th>Total Time (ms)</th><th>Share</th><th>Mean Time (ms)</th><th>Max Time (ms)</th>");
		sb.append("<th>CPU Time (ms)</th><th>Logical Reads (pages)</th><th>Aborted / Failed</th>");
		sb.append("<th>Context</th><th>SQL (masked)</th>");
		if (tables != null) {
			sb.append("<th>Tables (rows)</th>");
		}
		sb.append("</tr></thead>\n<tbody>\n");
		int rank = 1;
		for (SlowQueryStatement s : rows) {
			sb.append("<tr>");
			sb.append("<td class=\"num\">").append(rank++).append("</td>");
			sb.append("<td><code>").append(escapeHtml(s.identifier())).append("</code></td>");
			sb.append("<td class=\"num\">").append(s.executions()).append("</td>");
			sb.append("<td class=\"num\">").append(formatMs(s.totalTimeMs())).append("</td>");
			sb.append("<td class=\"num\">").append(escapeHtml(formatShare(report, s))).append("</td>");
			sb.append("<td class=\"num\">").append(formatMs(s.meanTimeMs())).append("</td>");
			sb.append("<td class=\"num\">").append(formatNullableMs(s.maxTimeMs())).append("</td>");
			sb.append("<td class=\"num\">").append(formatNullableMs(s.totalCpuTimeMs())).append("</td>");
			sb.append("<td class=\"num\">").append(formatNullableLong(s.totalLogicalReads())).append("</td>");
			sb.append("<td class=\"num\">").append(formatAbortedFailed(s)).append("</td>");
			sb.append("<td>").append(escapeHtml(formatContext(s))).append("</td>");
			sb.append("<td>");
			if (s.maskedText() != null) {
				sb.append("<pre class=\"sql\">").append(escapeHtml(s.maskedText())).append("</pre>");
			} else {
				sb.append("<span class=\"muted\">[").append(escapeHtml(s.textStatus().name())).append("]</span>");
			}
			sb.append("</td>");
			if (tables != null) {
				tables.appendCell(sb, s);
			}
			sb.append("</tr>\n");
		}
		sb.append("</tbody>\n</table>\n");
	}

	/** The details of a table appear once, after the rankings that link to them. */
	private static final class TableSection {
		private final SlowQuerySchemaContext context;
		private final Map<SlowQueryStatement, SlowQuerySchemaContext.StatementTables> used = new IdentityHashMap<>();
		private final List<String> shown = new ArrayList<>();

		TableSection(SlowQueryReport report, SlowQuerySchemaContext context) {
			this.context = context;
			for (int i = 0; i < report.statements().size(); i++) {
				used.put(report.statements().get(i), context.statements().get(i));
			}
		}

		void appendCell(StringBuilder sb, SlowQueryStatement statement) {
			SlowQuerySchemaContext.StatementTables tables = used.get(statement);
			List<String> lines = new ArrayList<>();
			for (String name : tables.tables()) {
				StringBuilder line = new StringBuilder(link(name));
				tables.synonyms().forEach((synonym, table) -> {
					if (table.equals(name)) {
						line.append(", synonym ").append(escapeHtml(synonym));
					}
				});
				SlowQuerySchemaContext.TableInfo table = context.tables().get(name);
				if (table.baseTables() == null) {
					line.append(", <span class=\"muted\">view without a readable definition</span>");
				} else if (!table.baseTables().isEmpty()) {
					line.append(", view of ").append(String.join(", ", table.baseTables().stream().map(this::link).toList()));
				}
				for (String missing : table.baseTablesNotFound()) {
					line.append("<br><span class=\"muted\">").append(escapeHtml(missing))
							.append(" in this view: not found in the schema file, or in several schemas</span>");
				}
				lines.add(line.toString());
			}
			for (SlowQuerySchemaContext.AmbiguousTable name : tables.ambiguous()) {
				lines.add("<span class=\"muted\">" + escapeHtml(name.name() + ": one of "
						+ String.join(", ", name.candidates())) + "</span>");
			}
			for (String name : tables.notFound()) {
				String table = tables.synonyms().get(name);
				lines.add("<span class=\"muted\">" + escapeHtml(name + (table != null ? " (synonym of " + table + ")" : ""))
						+ ": not in the schema file</span>");
			}
			sb.append("<td>").append(lines.isEmpty() ? "<span class=\"muted\">-</span>" : String.join("<br>", lines))
					.append("</td>");
		}

		private String link(String name) {
			if (!shown.contains(name)) {
				shown.add(name);
			}
			Long rows = context.tables().get(name).rows();
			return "<a href=\"#table-" + (shown.indexOf(name) + 1) + "\">" + escapeHtml(name) + "</a>"
					+ (rows != null ? " (" + formatRows(rows) + ")" : "");
		}

		void append(StringBuilder sb) {
			if (shown.isEmpty()) {
				return;
			}
			sb.append("<h2>Tables of the Statements</h2>\n");
			sb.append("<p>From the schema file. Row counts are those of the time when it was written, and mostly estimates.</p>\n");
			sb.append("<table class=\"ranking\">\n<thead><tr><th>Table</th><th>Rows</th><th>Primary Key</th>");
			sb.append("<th>Other Indexes</th><th>Partition Key</th></tr></thead>\n<tbody>\n");
			for (int i = 0; i < shown.size(); i++) {
				SlowQuerySchemaContext.TableInfo table = context.tables().get(shown.get(i));
				List<String> indexes = new ArrayList<>();
				for (SlowQuerySchemaContext.IndexInfo index : table.indexes()) {
					indexes.add(escapeHtml((index.name() != null ? index.name() + " " : "") + "("
							+ String.join(", ", index.columns()) + ")" + (index.unique() ? " unique" : "")));
				}
				sb.append("<tr id=\"table-").append(i + 1).append("\"><td>").append(escapeHtml(table.name()))
						.append("TABLE".equals(table.type()) ? ""
								: " (" + table.type().toLowerCase(Locale.ROOT).replace('_', ' ') + ")")
						.append("</td>");
				sb.append("<td class=\"num\">")
						.append(table.rows() != null ? formatRows(table.rows())
								: "<span class=\"muted\">" + NOT_AVAILABLE + "</span>")
						.append("</td>");
				appendList(sb, table.primaryKey().stream().map(SlowQueryReportHtmlWriter::escapeHtml).toList(), ", ");
				appendList(sb, indexes, "<br>");
				appendList(sb, table.partitionKey().isEmpty() ? List.of()
						: List.of(escapeHtml((table.partitionType() != null ? table.partitionType() + " " : "") + "("
								+ String.join(", ", table.partitionKey()) + ")")),
						"");
				sb.append("</tr>\n");
			}
			sb.append("</tbody>\n</table>\n");
		}

		private static void appendList(StringBuilder sb, List<String> values, String separator) {
			sb.append("<td>").append(values.isEmpty() ? "<span class=\"muted\">none</span>"
					: String.join(separator, values)).append("</td>");
		}

		private static String formatRows(long rows) {
			return String.format(Locale.ROOT, "%,d", rows);
		}
	}

	private static void appendComparisonSection(StringBuilder sb, SlowQueryComparison c, int limit) {
		sb.append("<h2>Comparison against Baseline</h2>\n");
		if (!c.warnings().isEmpty()) {
			sb.append("<div class=\"banner\">\n<strong>Comparison warnings</strong>\n<ul>\n");
			for (String warning : c.warnings()) {
				sb.append("<li>").append(escapeHtml(warning)).append("</li>\n");
			}
			sb.append("</ul>\n</div>\n");
		}
		sb.append("<table class=\"meta\">\n");
		appendMetaRow(sb, "Baseline Period",
				(c.baselinePeriodStart() != null ? c.baselinePeriodStart().toString() : "unknown") + " .. "
						+ c.baselinePeriodEnd() + " (length: "
						+ (c.baselineDuration() != null ? c.baselineDuration().toString() : "unknown") + ")");
		appendMetaRow(sb, "Current Period",
				(c.currentPeriodStart() != null ? c.currentPeriodStart().toString() : "unknown") + " .. "
						+ c.currentPeriodEnd() + " (length: "
						+ (c.currentDuration() != null ? c.currentDuration().toString() : "unknown") + ")");
		appendMetaRow(sb, "Thresholds",
				"ratio >= " + c.options().regressionRatio() + ", minExecutions >= "
						+ c.options().regressionMinExecutions() + ", minTotalTime >= "
						+ c.options().regressionMinTotalTime());
		appendMetaRow(sb, "Summary",
				"regressions=" + c.regressionCount() + ", belowMinimum=" + c.belowMinimumCount() + ", notComparable="
						+ c.notComparableCount() + ", onlyInCurrent=" + c.onlyInCurrentCount() + ", onlyInBaseline="
						+ c.onlyInBaselineCount());
		sb.append("</table>\n");

		List<SlowQueryStatementComparison> notable = c.statements().stream()
				.filter(s -> s.status() == StatementComparisonStatus.REGRESSION
						|| s.status() == StatementComparisonStatus.BELOW_MINIMUM
						|| s.status() == StatementComparisonStatus.NOT_COMPARABLE)
				.limit(limit).toList();
		if (notable.isEmpty()) {
			sb.append("<p>No regressions, below-minimum slowdowns or non-comparable statements.</p>\n");
			return;
		}
		sb.append("<table class=\"ranking\">\n<thead><tr>");
		sb.append("<th>Status</th><th>Match</th><th>Identifier</th>");
		sb.append("<th>Baseline Mean (ms) / Calls</th><th>Current Mean (ms) / Calls</th>");
		sb.append("<th>Ratio</th><th>Current Total (ms)</th><th>Reset / Period Start</th>");
		sb.append("<th>Notes</th><th>SQL (masked)</th>");
		sb.append("</tr></thead>\n<tbody>\n");
		for (SlowQueryStatementComparison s : notable) {
			sb.append("<tr>");
			sb.append("<td><strong>").append(escapeHtml(s.status().name())).append("</strong></td>");
			sb.append("<td>").append(escapeHtml(s.matchKind().name())).append("</td>");
			sb.append("<td><code>").append(escapeHtml(s.identifier())).append("</code></td>");
			sb.append("<td class=\"num\">").append(formatNullableMs(s.baselineMeanTimeMs())).append(" / ")
					.append(formatNullableLong(s.baselineExecutions())).append("</td>");
			sb.append("<td class=\"num\">").append(formatNullableMs(s.currentMeanTimeMs())).append(" / ")
					.append(formatNullableLong(s.currentExecutions())).append("</td>");
			sb.append("<td class=\"num\">")
					.append(s.meanTimeRatio() != null ? String.format(Locale.ROOT, "%.2fx", s.meanTimeRatio())
							: "<span class=\"muted\">" + NOT_AVAILABLE + "</span>")
					.append("</td>");
			sb.append("<td class=\"num\">").append(formatNullableMs(s.currentTotalTimeMs())).append("</td>");
			String resetInfo = (s.resetOccurred() ? "reset; " : "")
					+ (s.currentPeriodStart() != null ? s.currentPeriodStart().toString() : "unknown");
			sb.append("<td>").append(escapeHtml(resetInfo)).append("</td>");
			StringBuilder notes = new StringBuilder();
			if (s.estimate()) {
				notes.append("estimate");
			}
			if (s.note() != null) {
				if (!notes.isEmpty()) {
					notes.append("; ");
				}
				notes.append(s.note());
			}
			sb.append("<td>").append(notes.isEmpty() ? "<span class=\"muted\">-</span>" : escapeHtml(notes.toString()))
					.append("</td>");
			sb.append("<td>");
			if (s.maskedText() != null) {
				sb.append("<pre class=\"sql\">").append(escapeHtml(s.maskedText())).append("</pre>");
			} else {
				sb.append("<span class=\"muted\">[").append(escapeHtml(s.textStatus().name())).append("]</span>");
			}
			sb.append("</td></tr>\n");
		}
		sb.append("</tbody>\n</table>\n");
	}

	private static String formatShare(SlowQueryReport report, SlowQueryStatement s) {
		if (Boolean.FALSE.equals(s.topLevel())) {
			return "nested";
		}
		Double denom = report.totalMeasuredTimeMs();
		if (denom == null || denom <= 0.0) {
			return NOT_AVAILABLE;
		}
		return String.format(Locale.ROOT, "%.2f%%", (s.totalTimeMs() / denom) * 100.0);
	}

	private static String formatMs(double ms) {
		return String.format(Locale.ROOT, "%.2f", ms);
	}

	private static String formatNullableMs(Double ms) {
		return ms != null ? formatMs(ms) : "<span class=\"muted\">" + NOT_AVAILABLE + "</span>";
	}

	private static String formatNullableLong(Long value) {
		return value != null ? Long.toString(value) : "<span class=\"muted\">" + NOT_AVAILABLE + "</span>";
	}

	private static String formatAbortedFailed(SlowQueryStatement s) {
		if (s.abortedExecutions() == null && s.failedExecutions() == null) {
			return "<span class=\"muted\">" + NOT_AVAILABLE + "</span>";
		}
		String aborted = s.abortedExecutions() != null ? Long.toString(s.abortedExecutions()) : NOT_AVAILABLE;
		String failed = s.failedExecutions() != null ? Long.toString(s.failedExecutions()) : NOT_AVAILABLE;
		return escapeHtml(aborted + " / " + failed);
	}

	private static String formatContext(SlowQueryStatement s) {
		List<String> parts = new ArrayList<>();
		if (s.sqlId() != null) {
			parts.add("sql_id=" + s.sqlId());
			parts.add("schema=" + (s.schema() != null ? s.schema() : "unknown"));
		}
		if (s.module() != null) {
			parts.add("module=" + s.module().displayName());
		}
		if (s.topLevel() != null) {
			parts.add(Boolean.TRUE.equals(s.topLevel()) ? "top-level" : "nested");
		}
		if (s.textCount() != null || s.planCount() != null) {
			parts.add("texts=" + (s.textCount() != null ? s.textCount() : NOT_AVAILABLE) + ", plans="
					+ (s.planCount() != null ? s.planCount() : NOT_AVAILABLE));
		}
		return parts.isEmpty() ? NOT_AVAILABLE : String.join("; ", parts);
	}

	private static List<SlowQueryStatement> topN(List<SlowQueryStatement> statements,
			Comparator<SlowQueryStatement> comparator, int limit) {
		List<SlowQueryStatement> copy = new ArrayList<>(statements);
		copy.sort(comparator);
		return copy.size() > limit ? copy.subList(0, limit) : copy;
	}

	static String escapeHtml(String s) {
		if (s == null) {
			return "";
		}
		StringBuilder out = new StringBuilder(s.length() + 16);
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
			case '&' -> out.append("&amp;");
			case '<' -> out.append("&lt;");
			case '>' -> out.append("&gt;");
			case '"' -> out.append("&quot;");
			case '\'' -> out.append("&#39;");
			default -> out.append(c);
			}
		}
		return out.toString();
	}
}
