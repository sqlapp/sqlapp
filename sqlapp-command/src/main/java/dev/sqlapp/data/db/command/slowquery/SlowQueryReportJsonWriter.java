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
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;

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
		Path path = file.toPath();
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.writeString(path, toJson(report), StandardCharsets.UTF_8);
	}

	/**
	 * Converts {@code report} to formatted JSON.
	 */
	public static String toJson(SlowQueryReport report) {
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
		for (SlowQueryStatement stmt : report.statements()) {
			statements.add(toStatementMap(stmt));
		}
		root.put("statements", statements);
		return MAPPER.writeValueAsString(root);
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
		return map;
	}
}
