/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryComparison;
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serializes {@link SlowQueryReport} to JSON without JDBC URLs, user names or
 * unmasked SQL literals.
 */
public final class SlowQueryReportJsonWriter {

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private SlowQueryReportJsonWriter() {
	}

	/**
	 * Writes the report to {@code file} in UTF-8, creating parent directories when
	 * needed.
	 */
	public static void write(SlowQueryReport report, File file) throws IOException {
		write(report, null, null, file);
	}

	/**
	 * Writes the report (and optional comparison and schema context) to {@code file}
	 * in UTF-8, creating parent directories when needed.
	 */
	public static void write(SlowQueryReport report, SlowQueryComparison comparison, SlowQuerySchemaContext context,
			File file) throws IOException {
		Path path = file.toPath();
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.writeString(path, toJson(report, comparison, context), StandardCharsets.UTF_8);
	}

	/**
	 * Converts {@code report} to formatted JSON.
	 */
	public static String toJson(SlowQueryReport report) {
		return toJson(report, null, null);
	}

	/**
	 * Converts {@code report} and optional {@code comparison} and {@code context} to
	 * formatted JSON.
	 */
	public static String toJson(SlowQueryReport report, SlowQueryComparison comparison,
			SlowQuerySchemaContext context) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", report.formatVersion());
		root.put("databaseProduct", report.databaseProduct());
		root.put("databaseVersion", report.databaseVersion());
		root.put("databaseIdentity", toIdentityMap(report.databaseIdentity()));
		root.put("reportedAt", report.reportedAt().toString());
		root.put("source", report.source().name());
		root.put("sourceDetails", report.sourceDetails());
		root.put("aggregation", report.aggregation().name());
		root.put("periodStart", report.periodStart() != null ? report.periodStart().toString() : null);
		root.put("periodEnd", report.periodEnd().toString());
		root.put("pageSizeBytes", report.pageSizeBytes());
		root.put("complete", report.complete());
		root.put("incompleteReasons", report.incompleteReasons());
		root.put("truncated", report.truncated());
		root.put("totalStatementCount", report.totalStatementCount());
		root.put("totalMeasuredTimeMs", report.totalMeasuredTimeMs());
		root.put("hiddenStatements", toHiddenMap(report.hiddenStatements()));
		List<Map<String, Object>> statements = new ArrayList<>(report.statements().size());
		for (int i = 0; i < report.statements().size(); i++) {
			Map<String, Object> map = toStatementMap(report.statements().get(i));
			if (context != null) {
				SlowQuerySchemaContext.StatementTables used = context.statements().get(i);
				map.put("tables", used.tables());
				map.put("tablesNotFound", used.notFound());
				map.put("tablesAmbiguous", used.ambiguous());
				map.put("tableSynonyms", used.synonyms());
			}
			statements.add(map);
		}
		root.put("statements", statements);
		if (context != null) {
			root.put("tables", context.tables().values());
		}
		if (comparison != null) {
			root.put("comparison", toComparisonMap(comparison));
		}
		return MAPPER.writeValueAsString(root);
	}

	private static Map<String, Object> toComparisonMap(SlowQueryComparison c) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("baselinePeriodStart", c.baselinePeriodStart() != null ? c.baselinePeriodStart().toString() : null);
		map.put("baselinePeriodEnd", c.baselinePeriodEnd().toString());
		map.put("baselineDuration", c.baselineDuration() != null ? c.baselineDuration().toString() : null);
		map.put("currentPeriodStart", c.currentPeriodStart() != null ? c.currentPeriodStart().toString() : null);
		map.put("currentPeriodEnd", c.currentPeriodEnd().toString());
		map.put("currentDuration", c.currentDuration() != null ? c.currentDuration().toString() : null);
		map.put("sameDatabase", c.sameDatabase());
		map.put("sameMajorVersion", c.sameMajorVersion());
		Map<String, Object> thresholds = new LinkedHashMap<>();
		thresholds.put("regressionRatio", c.options().regressionRatio());
		thresholds.put("regressionMinExecutions", c.options().regressionMinExecutions());
		thresholds.put("regressionMinTotalTime", c.options().regressionMinTotalTime().toString());
		map.put("thresholds", thresholds);
		map.put("warnings", c.warnings());
		map.put("regressionCount", c.regressionCount());
		map.put("belowMinimumCount", c.belowMinimumCount());
		map.put("notComparableCount", c.notComparableCount());
		map.put("onlyInBaselineCount", c.onlyInBaselineCount());
		map.put("onlyInCurrentCount", c.onlyInCurrentCount());
		List<Map<String, Object>> stmts = new ArrayList<>(c.statements().size());
		for (SlowQueryStatementComparison sc : c.statements()) {
			stmts.add(toStatementComparisonMap(sc));
		}
		map.put("statements", stmts);
		return map;
	}

	private static Map<String, Object> toStatementComparisonMap(SlowQueryStatementComparison s) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("identifier", s.identifier());
		map.put("module", toModuleMap(s.module()));
		map.put("topLevel", s.topLevel());
		map.put("matchKind", s.matchKind().name());
		map.put("status", s.status().name());
		map.put("estimate", s.estimate());
		map.put("resetOccurred", s.resetOccurred());
		map.put("currentPeriodStart", s.currentPeriodStart() != null ? s.currentPeriodStart().toString() : null);
		map.put("baselineExecutions", s.baselineExecutions());
		map.put("baselineTotalTimeMs", s.baselineTotalTimeMs());
		map.put("baselineMeanTimeMs", s.baselineMeanTimeMs());
		map.put("currentExecutions", s.currentExecutions());
		map.put("currentTotalTimeMs", s.currentTotalTimeMs());
		map.put("currentMeanTimeMs", s.currentMeanTimeMs());
		map.put("meanTimeRatio", s.meanTimeRatio());
		map.put("meanTimeDeltaMs", s.meanTimeDeltaMs());
		map.put("totalTimeDeltaMs", s.totalTimeDeltaMs());
		map.put("baselineLogicalReads", s.baselineLogicalReads());
		map.put("currentLogicalReads", s.currentLogicalReads());
		map.put("textStatus", s.textStatus().name());
		map.put("maskedText", s.maskedText());
		map.put("textFingerprint", s.textFingerprint());
		map.put("note", s.note());
		return map;
	}

	private static Map<String, Object> toIdentityMap(DatabaseIdentity id) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("systemIdentifier", id.systemIdentifier());
		map.put("databaseId", id.databaseId());
		map.put("databaseName", id.databaseName());
		return map;
	}

	private static Map<String, Object> toHiddenMap(HiddenStatementsSummary hidden) {
		if (hidden == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("count", hidden.count());
		map.put("totalTimeMs", hidden.totalTimeMs());
		map.put("shareOfTotalTime", hidden.shareOfTotalTime());
		return map;
	}

	private static Map<String, Object> toModuleMap(SlowQueryModule module) {
		if (module == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("schemaName", module.schemaName());
		map.put("objectName", module.objectName());
		map.put("unresolvedObjectId", module.unresolvedObjectId());
		map.put("resolved", module.resolved());
		return map;
	}

	private static Map<String, Object> toStatementMap(SlowQueryStatement s) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("identifier", s.identifier());
		map.put("module", toModuleMap(s.module()));
		map.put("topLevel", s.topLevel());
		map.put("executions", s.executions());
		map.put("totalTimeMs", s.totalTimeMs());
		map.put("meanTimeMs", s.meanTimeMs());
		map.put("maxTimeMs", s.maxTimeMs());
		map.put("totalCpuTimeMs", s.totalCpuTimeMs());
		map.put("meanCpuTimeMs", s.meanCpuTimeMs());
		map.put("totalLogicalReads", s.totalLogicalReads());
		map.put("meanLogicalReads", s.meanLogicalReads());
		map.put("abortedExecutions", s.abortedExecutions());
		map.put("failedExecutions", s.failedExecutions());
		map.put("textCount", s.textCount());
		map.put("planCount", s.planCount());
		map.put("statsSince", s.statsSince() != null ? s.statsSince().toString() : null);
		map.put("textStatus", s.textStatus().name());
		map.put("maskedText", s.maskedText());
		map.put("textFingerprint", s.textFingerprint());
		map.put("sqlId", s.sqlId());
		map.put("schema", s.schema());
		return map;
	}
}
