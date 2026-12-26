/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a {@link SlowQueryReport} JSON file written by
 * {@link SlowQueryReportJsonWriter} for baseline comparison.
 */
public final class SlowQueryReportJsonReader {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private SlowQueryReportJsonReader() {
	}

	/**
	 * Reads a baseline report from {@code file}.
	 *
	 * @throws CommandException when the file cannot be read, is invalid JSON, or
	 *                          has an unsupported format version
	 */
	public static SlowQueryReport read(File file) {
		String json;
		try {
			json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new CommandException("Baseline slow query report cannot be read: " + file + ": " + e.getMessage(), e);
		}
		return read(json);
	}

	/**
	 * Parses a baseline report from JSON text.
	 */
	public static SlowQueryReport read(String json) {
		JsonNode root;
		try {
			root = MAPPER.readTree(json);
		} catch (JacksonException e) {
			throw new CommandException("Baseline slow query report is not valid JSON: " + e.getOriginalMessage(), e);
		}
		if (root == null || !root.isObject()) {
			throw new CommandException("Baseline slow query report must be a JSON object.");
		}
		int formatVersion = root.path("formatVersion").asInt(-1);
		if (formatVersion != SlowQueryReport.FORMAT_VERSION) {
			throw new CommandException("Unsupported baseline slow query report formatVersion: " + formatVersion
					+ " (expected " + SlowQueryReport.FORMAT_VERSION + ").");
		}
		try {
			String databaseProduct = requiredText(root, "databaseProduct");
			String databaseVersion = nullableText(root, "databaseVersion");
			DatabaseIdentity identity = readIdentity(root.get("databaseIdentity"));
			Instant reportedAt = Instant.parse(requiredText(root, "reportedAt"));
			SlowQuerySource source = SlowQuerySource.valueOf(requiredText(root, "source"));
			Map<String, Object> sourceDetails = readSourceDetails(root.get("sourceDetails"));
			SlowQueryAggregation aggregation = SlowQueryAggregation.valueOf(requiredText(root, "aggregation"));
			Instant periodStart = nullableInstant(root, "periodStart");
			Instant periodEnd = Instant.parse(requiredText(root, "periodEnd"));
			Integer pageSizeBytes = nullableInt(root, "pageSizeBytes");
			boolean complete = root.path("complete").asBoolean(true);
			List<String> incompleteReasons = readStringList(root.get("incompleteReasons"));
			boolean truncated = root.path("truncated").asBoolean(false);
			int totalStatementCount = root.path("totalStatementCount").asInt(0);
			Double totalMeasuredTimeMs = nullableDouble(root, "totalMeasuredTimeMs");
			HiddenStatementsSummary hidden = readHidden(root.get("hiddenStatements"));
			List<SlowQueryStatement> statements = readStatements(root.get("statements"));

			return new SlowQueryReport(formatVersion, databaseProduct, databaseVersion, identity, reportedAt, source,
					sourceDetails, aggregation, periodStart, periodEnd, pageSizeBytes, complete, incompleteReasons,
					truncated, totalStatementCount, totalMeasuredTimeMs, hidden, statements);
		} catch (RuntimeException e) {
			if (e instanceof CommandException ce) {
				throw ce;
			}
			throw new CommandException("Invalid baseline slow query report: " + e.getMessage(), e);
		}
	}

	private static DatabaseIdentity readIdentity(JsonNode node) {
		if (node == null || node.isNull() || !node.isObject()) {
			return DatabaseIdentity.UNKNOWN;
		}
		return new DatabaseIdentity(nullableText(node, "systemIdentifier"), nullableText(node, "databaseId"),
				nullableText(node, "databaseName"));
	}

	private static Map<String, Object> readSourceDetails(JsonNode node) {
		if (node == null || node.isNull() || !node.isObject()) {
			return Map.of();
		}
		Map<String, Object> map = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> entry : node.properties()) {
			JsonNode v = entry.getValue();
			if (v == null || v.isNull()) {
				map.put(entry.getKey(), null);
			} else if (v.isIntegralNumber()) {
				map.put(entry.getKey(), v.longValue());
			} else if (v.isFloatingPointNumber()) {
				map.put(entry.getKey(), v.doubleValue());
			} else if (v.isBoolean()) {
				map.put(entry.getKey(), v.booleanValue());
			} else {
				map.put(entry.getKey(), v.asString());
			}
		}
		return map;
	}

	private static HiddenStatementsSummary readHidden(JsonNode node) {
		if (node == null || node.isNull() || !node.isObject()) {
			return null;
		}
		return new HiddenStatementsSummary(node.path("count").asLong(0), node.path("totalTimeMs").asDouble(0.0),
				nullableDouble(node, "shareOfTotalTime"));
	}

	private static SlowQueryModule readModule(JsonNode node) {
		if (node == null || node.isNull() || !node.isObject()) {
			return null;
		}
		return new SlowQueryModule(nullableText(node, "schemaName"), nullableText(node, "objectName"),
				nullableText(node, "unresolvedObjectId"));
	}

	private static List<SlowQueryStatement> readStatements(JsonNode node) {
		if (node == null || node.isNull() || !node.isArray()) {
			return List.of();
		}
		List<SlowQueryStatement> list = new ArrayList<>(node.size());
		for (JsonNode s : node) {
			list.add(new SlowQueryStatement(requiredText(s, "identifier"), readModule(s.get("module")),
					nullableBoolean(s, "topLevel"), s.path("executions").asLong(0), s.path("totalTimeMs").asDouble(0.0),
					s.path("meanTimeMs").asDouble(0.0), nullableDouble(s, "maxTimeMs"),
					nullableDouble(s, "totalCpuTimeMs"), nullableDouble(s, "meanCpuTimeMs"),
					nullableLong(s, "totalLogicalReads"), nullableDouble(s, "meanLogicalReads"),
					nullableLong(s, "abortedExecutions"), nullableLong(s, "failedExecutions"),
					nullableInt(s, "textCount"), nullableInt(s, "planCount"), nullableInstant(s, "statsSince"),
					StatementTextStatus.valueOf(requiredText(s, "textStatus")), nullableText(s, "maskedText"),
					nullableText(s, "textFingerprint"), nullableText(s, "sqlId"),
					nullableText(s, "schema")));
		}
		return list;
	}

	private static List<String> readStringList(JsonNode node) {
		if (node == null || node.isNull() || !node.isArray()) {
			return List.of();
		}
		List<String> list = new ArrayList<>(node.size());
		for (JsonNode item : node) {
			if (item != null && !item.isNull()) {
				list.add(item.asString());
			}
		}
		return list;
	}

	private static String requiredText(JsonNode node, String field) {
		JsonNode child = node.get(field);
		if (child == null || child.isNull() || child.asString().isBlank()) {
			throw new CommandException("Baseline slow query report is missing required field: " + field);
		}
		return child.asString();
	}

	private static String nullableText(JsonNode node, String field) {
		JsonNode child = node.get(field);
		return (child == null || child.isNull()) ? null : child.asString();
	}

	private static Instant nullableInstant(JsonNode node, String field) {
		String s = nullableText(node, field);
		return s == null ? null : Instant.parse(s);
	}

	private static Integer nullableInt(JsonNode node, String field) {
		JsonNode child = node.get(field);
		return (child == null || child.isNull()) ? null : child.intValue();
	}

	private static Long nullableLong(JsonNode node, String field) {
		JsonNode child = node.get(field);
		return (child == null || child.isNull()) ? null : child.longValue();
	}

	private static Double nullableDouble(JsonNode node, String field) {
		JsonNode child = node.get(field);
		return (child == null || child.isNull()) ? null : child.doubleValue();
	}

	private static Boolean nullableBoolean(JsonNode node, String field) {
		JsonNode child = node.get(field);
		return (child == null || child.isNull()) ? null : child.booleanValue();
	}
}
