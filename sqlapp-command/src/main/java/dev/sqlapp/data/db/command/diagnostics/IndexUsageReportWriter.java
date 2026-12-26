/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;
import dev.sqlapp.data.db.indexusage.IndexUsageReport.Candidate;
import dev.sqlapp.data.db.indexusage.IndexUsageReport.Kind;

/**
 * JSON, Markdown and console forms of an index usage report. The connection URL
 * and credentials are never recorded.
 */
public final class IndexUsageReportWriter {
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.index-usage-report";
	/** Current JSON format version. */
	public static final int FORMAT_VERSION = 1;
	/** Statement printed in every form of the report. */
	public static final String NOTICE = "These are candidates to review, not indexes that are safe to drop. Reads on "
			+ "other servers, such as replicas, and work that runs less often than the observed period are not counted, "
			+ "and an index named in a query hint is needed even without reads.";

	private static final int CONSOLE_LIMIT = 20;
	private static final String[] UNITS = { "B", "KiB", "MiB", "GiB", "TiB" };

	private IndexUsageReportWriter() {
	}

	// ------------------------------------------------------------------ JSON

	public static String toJson(final IndexUsageReport report, final Instant generatedAt) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("artifactType", ARTIFACT_TYPE);
		map.put("formatVersion", FORMAT_VERSION);
		map.put("generatedAt", generatedAt.toString());
		map.put("producerVersion", DdlRiskReport.producerVersion());
		map.put("notice", NOTICE);
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", report.productName());
		database.put("version", report.productVersion());
		database.put("name", report.databaseName());
		map.put("database", database);
		final Map<String, Object> settings = new LinkedHashMap<>();
		settings.put("schemas", report.options().schemas());
		settings.put("excludeObjects", report.options().excludeObjects());
		settings.put("minObservationPeriod", report.options().minObservationPeriod().toString());
		settings.put("statementTimeout", report.options().statementTimeout().toString());
		map.put("settings", settings);
		final Map<String, Object> statistics = new LinkedHashMap<>();
		statistics.put("readAt", report.readAt().toString());
		statistics.put("countersSince", text(report.countersSince()));
		statistics.put("usageUndecidedReason", report.usageUndecided());
		statistics.put("writesCount", report.writesPerTable() ? "TABLE_ROWS" : "INDEX_CHANGES");
		statistics.put("sources", report.sources());
		statistics.put("notes", report.notes());
		map.put("statistics", statistics);
		final Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("checkedIndexes", report.checkedIndexes());
		summary.put("unusableIndexes", report.unusableIndexes());
		summary.put("incompleteReason", report.incompleteReason());
		summary.put("candidates", report.candidates().size());
		final Map<String, Object> kinds = new LinkedHashMap<>();
		for (final Kind kind : Kind.values()) {
			kinds.put(kind.name(), report.count(kind));
		}
		summary.put("candidatesByKind", kinds);
		summary.put("undecided", report.undecided().size());
		summary.put("unmatchedPatterns", report.unmatchedPatterns());
		map.put("summary", summary);
		final List<Object> candidates = new ArrayList<>();
		for (final Candidate candidate : report.candidates()) {
			final Map<String, Object> value = index(candidate.index());
			value.put("kinds", candidate.kinds().stream().map(Kind::name).toList());
			value.put("coveredBy", candidate.coveredBy() == null ? null : index(candidate.coveredBy()));
			value.put("cautions", candidate.cautions());
			candidates.add(value);
		}
		map.put("candidates", candidates);
		map.put("undecided", report.undecided().stream().map(IndexUsageReportWriter::index).toList());
		return DdlRiskReport.write(DdlRiskReport.withFingerprint(map));
	}

	private static Map<String, Object> index(final IndexInfo index) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("target", DdlRiskReport.target(index.target()));
		map.put("definition", index.definition());
		map.put("role", index.role().name());
		map.put("sizeBytes", index.sizeBytes());
		map.put("reads", index.reads());
		map.put("writes", index.writes());
		map.put("lastRead", text(index.lastRead()));
		return map;
	}

	private static String text(final Object value) {
		return value == null ? null : value.toString();
	}

	// ------------------------------------------------------------------ text

	/** Console summary with the largest candidates. */
	public static String toText(final IndexUsageReport report) {
		final String nl = System.lineSeparator();
		final StringBuilder text = new StringBuilder("Index usage report (").append(report.productName()).append(' ')
				.append(report.productVersion()).append(')').append(nl);
		for (final String line : summary(report)) {
			text.append("  ").append(line).append(nl);
		}
		report.candidates().stream().limit(CONSOLE_LIMIT).forEach(candidate -> {
			text.append("  ").append(kinds(candidate)).append(' ').append(candidate.index().target().displayName())
					.append(" (").append(size(candidate.index().sizeBytes())).append(", reads ")
					.append(number(candidate.index().reads())).append(')');
			if (candidate.coveredBy() != null) {
				text.append(", covered by ").append(candidate.coveredBy().target().name());
			}
			text.append(nl);
		});
		if (report.candidates().size() > CONSOLE_LIMIT) {
			text.append("  ... and ").append(report.candidates().size() - CONSOLE_LIMIT)
					.append(" smaller candidate(s); see the reports").append(nl);
		}
		return text.append("  ").append(NOTICE).append(nl).toString();
	}

	private static List<String> summary(final IndexUsageReport report) {
		final List<String> lines = new ArrayList<>();
		lines.add("Indexes checked: " + report.checkedIndexes());
		lines.add("Candidates: " + report.candidates().size() + " (duplicate " + report.count(Kind.DUPLICATE)
				+ ", redundant " + report.count(Kind.REDUNDANT) + ", unused " + report.count(Kind.UNUSED) + ")");
		lines.add("Counters since: "
				+ (report.countersSince() == null ? "not known" : report.countersSince().toString()) + ", read at "
				+ report.readAt());
		if (report.usageUndecided() != null) {
			lines.add("WARNING: unused indexes were not decided. " + report.usageUndecided());
		}
		if (!report.undecided().isEmpty()) {
			lines.add("Without a read, but not observed long enough: " + report.undecided().size());
		}
		if (report.incompleteReason() != null) {
			lines.add("WARNING: indexes can be missing. " + report.incompleteReason());
		}
		if (report.unusableIndexes() > 0) {
			lines.add("Invalid or disabled indexes, not analyzed: " + report.unusableIndexes()
					+ "; see checkDatabaseHealth");
		}
		for (final String pattern : report.unmatchedPatterns()) {
			lines.add("WARNING: the setting matched nothing: " + pattern);
		}
		return lines;
	}

	/** Markdown report for review. */
	public static String toMarkdown(final IndexUsageReport report) {
		final String nl = "\n";
		final StringBuilder md = new StringBuilder("# Index usage report").append(nl).append(nl);
		md.append("> ").append(NOTICE).append(nl).append(nl);
		md.append("- Database: ")
				.append(DdlRiskReport.escape(report.productName() + " " + report.productVersion()
						+ (report.databaseName() == null ? "" : ", " + report.databaseName())))
				.append(nl);
		summary(report).forEach(line -> md.append("- ").append(DdlRiskReport.escape(line)).append(nl));
		report.notes().forEach(note -> md.append("- Note: ").append(DdlRiskReport.escape(note)).append(nl));
		md.append(nl).append("## Candidates").append(nl).append(nl);
		if (report.candidates().isEmpty()) {
			md.append("None.").append(nl);
		} else {
			header(md, report, "Why | Covered by | Check first");
			for (final Candidate candidate : report.candidates()) {
				row(md, candidate.index());
				final IndexInfo cover = candidate.coveredBy();
				md.append(kinds(candidate)).append(" | ")
						.append(cover == null ? "" : DdlRiskReport.escape(cover.target().name() + ": " + cover.definition()))
						.append(" | ").append(DdlRiskReport.escape(String.join(" ", candidate.cautions())))
						.append(" |").append(nl);
			}
		}
		if (!report.undecided().isEmpty()) {
			md.append(nl).append("## Without a read, but not observed long enough").append(nl).append(nl);
			header(md, report, null);
			for (final IndexInfo index : report.undecided()) {
				row(md, index);
				md.append(nl);
			}
		}
		return md.toString();
	}

	private static void header(final StringBuilder md, final IndexUsageReport report, final String more) {
		md.append("| Index | Definition | Size | Reads | ").append(report.writesPerTable() ? "Table changes" : "Writes")
				.append(" | Last read |").append(more == null ? "" : " " + more + " |").append("\n")
				.append("|---|---|---:|---:|---:|---|").append(more == null ? "" : "---|---|---|").append("\n");
	}

	private static void row(final StringBuilder md, final IndexInfo index) {
		md.append("| ").append(DdlRiskReport.escape(index.target().displayName())).append(" | ")
				.append(DdlRiskReport.escape(index.definition())).append(" | ").append(size(index.sizeBytes()))
				.append(" | ").append(number(index.reads())).append(" | ").append(number(index.writes()))
				.append(" | ").append(index.lastRead() == null ? "" : index.lastRead()).append(" | ");
	}

	private static String kinds(final Candidate candidate) {
		return String.join(", ", candidate.kinds().stream().map(Kind::name).toList());
	}

	private static String number(final Long value) {
		return value == null ? "not known" : value.toString();
	}

	/** Size with a binary unit and at most one decimal. */
	static String size(final Long bytes) {
		if (bytes == null) {
			return "size not known";
		}
		BigDecimal value = BigDecimal.valueOf(bytes);
		int unit = 0;
		while (unit < UNITS.length - 1 && value.compareTo(BigDecimal.valueOf(1024)) >= 0) {
			value = value.divide(BigDecimal.valueOf(1024));
			unit++;
		}
		value = value.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros();
		return (value.scale() < 0 ? value.setScale(0) : value).toPlainString() + " " + UNITS[unit];
	}
}
