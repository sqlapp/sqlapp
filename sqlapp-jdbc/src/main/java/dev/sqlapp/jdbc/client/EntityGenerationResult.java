/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.List;

/**
 * Successful in-memory generation. Sources are UTF-8 text, with LF and a final
 * newline.
 * 
 * @param sources         resolved source units in catalog/schema/table order
 * @param diagnostics     collected warnings; generation errors throw
 *                        EntityGenerationException
 * @param planFingerprint deterministic versioned SHA-256 plan fingerprint
 */
public record EntityGenerationResult(List<SourceUnit> sources, List<Diagnostic> diagnostics, String planFingerprint) {
	public static final int FORMAT_VERSION = 1;

	public EntityGenerationResult {
		sources = List.copyOf(sources);
		diagnostics = List.copyOf(diagnostics);
	}

	/**
	 * Exact SQL identity; null qualifiers mean unspecified, never a dotted-name
	 * encoding.
	 * 
	 * @param catalog catalog name or null
	 * @param schema  schema name or null
	 * @param name    literal table name
	 */
	public record TableIdentity(String catalog, String schema, String name) {
		@Override
		public String toString() {
			return "[catalog=" + catalog + ", schema=" + schema + ", table=" + name + "]";
		}
	}

	/**
	 * A mapped column in Schema column order. All numeric and boolean scalars are
	 * boxed.
	 * 
	 * @param column    exact column name
	 * @param name      Java property name
	 * @param javaType  source spelling of the Java type
	 * @param idOrder   zero-based primary-key order, or null for a non-key
	 * @param generated whether DbGenerated is emitted
	 * @param writable  false for computed columns and ROWVERSION
	 * @param nullable  whether the SQL column permits null (Java values always
	 *                  remain nullable)
	 * @param json emit a property-scoped JSON mapping
	 * @param ignoreUnknownProperties ignore unknown Bean members when json is true
	 */
	public record Property(String column, String name, String javaType, Integer idOrder, boolean generated,
			boolean writable, boolean nullable, boolean json, boolean ignoreUnknownProperties) {
		public Property(final String column, final String name, final String javaType, final Integer idOrder,
				final boolean generated, final boolean writable, final boolean nullable) {
			this(column, name, javaType, idOrder, generated, writable, nullable, false, false);
		}
	}

	/**
	 * One source unit; the generator never publishes it to the filesystem.
	 * 
	 * @param table        resolved input identity
	 * @param mapping      emitted annotation identity, with only the chosen
	 *                     qualifiers
	 * @param className    simple Java class name
	 * @param relativePath package-relative path using '/', independent of the host
	 * @param source       UTF-8 source text with LF and a final newline
	 * @param properties   mapped columns in Schema column order
	 */
	public record SourceUnit(TableIdentity table, TableIdentity mapping, String className, String relativePath,
			String source, List<Property> properties) {
		public SourceUnit {
			properties = List.copyOf(properties);
		}
	}

	public enum Severity {
		ERROR, WARNING
	}

	public enum Code {
		INVALID_INPUT, INVALID_OPTIONS, INVALID_SELECTION, INVALID_OVERRIDE, INVALID_NAME, NAME_COLLISION, NO_TABLES,
		NO_MAPPED_COLUMNS, UNSUPPORTED_TABLE, UNSUPPORTED_TYPE, INCOMPATIBLE_TYPE, AMBIGUOUS_QUALIFICATION,
		UNVERIFIED_TYPE, NO_PRIMARY_KEY, EXCLUDED_TABLE, EXCLUDED_COLUMN, HIDDEN_COLUMN_EXCLUDED,
		HIDDEN_COLUMN_INCLUDED, AUTO_INCREMENT_TYPE_WITHOUT_GENERATION, DATABASE_DEFAULT, COMPUTED_COLUMN, ROWVERSION,
		GENERATED_VALUE_RETRIEVAL, TREE_GENERATED_COLUMN, IDENTITY_WITH_OTHER_GENERATED
	}

	/**
	 * One typed diagnostic, shared by successful results and generation exceptions.
	 * 
	 * @param severity ERROR or WARNING
	 * @param code     stable reason code
	 * @param table    exact table identity, or null for an input/option diagnostic
	 * @param column   exact column name, or null for a table/input/option
	 *                 diagnostic
	 * @param message  actionable explanation, without a timestamp or machine path
	 */
	public record Diagnostic(Severity severity, Code code, TableIdentity table, String column, String message) {
		@Override
		public String toString() {
			return code + " " + (table == null ? "options" : table) + (column == null ? "" : " column=[" + column + "]")
					+ ": " + message;
		}
	}
}
