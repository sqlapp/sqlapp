/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Mview;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;

/**
 * Row counts, indexes and partition keys of the tables that reported statements
 * use, taken from a Schema model. A name that the model does not have, or has more
 * than once, is reported as such and never guessed.
 *
 * @param tables     tables of all statements by qualified name, in the order of the
 *                   statements
 * @param statements tables of each statement, in the order of the report
 */
public record SlowQuerySchemaContext(Map<String, TableInfo> tables, List<StatementTables> statements) {

	/**
	 * @param tables    qualified names, keys of {@link SlowQuerySchemaContext#tables()}
	 * @param notFound  names that the schema does not have, such as system views,
	 *                  temporary tables and synonyms
	 * @param ambiguous names without a schema that several schemas have
	 */
	public record StatementTables(List<String> tables, List<String> notFound, List<AmbiguousTable> ambiguous) {
	}

	/** @param candidates qualified names of the tables with this name */
	public record AmbiguousTable(String name, List<String> candidates) {
	}

	/**
	 * @param type          {@code TABLE}, {@code VIEW} or {@code MATERIALIZED_VIEW}
	 * @param rows          number of rows when the schema was read, mostly an estimate
	 *                      of the database, or {@code null} when unknown
	 * @param primaryKey    columns of the primary key, or an empty list
	 * @param indexes       other indexes and unique constraints
	 * @param partitionType for example {@code Range}, or {@code null}
	 * @param partitionKey  columns or expressions, or an empty list
	 */
	public record TableInfo(String name, String type, Long rows, List<String> primaryKey, List<IndexInfo> indexes,
			String partitionType, List<String> partitionKey) {
	}

	/** An index or a unique constraint. */
	public record IndexInfo(String name, boolean unique, List<String> columns) {
	}

	public SlowQuerySchemaContext {
		tables = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(tables));
		statements = List.copyOf(statements);
	}

	/**
	 * Digests of MySQL and MariaDB write a name without quotes that is also a keyword
	 * as the keyword, and synonyms as one of them: a table {@code user} is
	 * {@code SYSTEM_USER}. Checked with every keyword on MariaDB 10.5, 11.4 and 11.8
	 * and MySQL 8.4.
	 */
	private static final Map<String, String> DIGEST_SYNONYMS = Map.ofEntries(Map.entry("SYSTEM_USER", "USER"),
			Map.entry("FIELDS", "COLUMNS"), Map.entry("SOME", "ANY"), Map.entry("SCHEMA", "DATABASE"),
			Map.entry("SQL_TSI_SECOND", "SECOND"), Map.entry("SQL_TSI_MINUTE", "MINUTE"),
			Map.entry("SQL_TSI_HOUR", "HOUR"), Map.entry("SQL_TSI_DAY", "DAY"),
			Map.entry("WEEK", "SQL_TSI_WEEK"), Map.entry("SQL_TSI_MONTH", "MONTH"),
			Map.entry("SQL_TSI_QUARTER", "QUARTER"), Map.entry("YEAR", "SQL_TSI_YEAR"),
			Map.entry("RELAY_THREAD", "IO_THREAD"), Map.entry("SLAVE", "REPLICA"), Map.entry("SLAVES", "REPLICAS"),
			Map.entry("SLAVE_POS", "REPLICA_POS"));

	/** Looks up the tables of all statements in {@code catalog}. */
	public static SlowQuerySchemaContext create(SlowQueryReport report, Catalog catalog) {
		Map<String, List<Table>> byName = new LinkedHashMap<>();
		for (Schema schema : catalog.getSchemas()) {
			schema.getTables().forEach(table -> add(byName, table));
			schema.getViews().forEach(table -> add(byName, table));
			schema.getMviews().forEach(table -> add(byName, table));
		}
		Map<Table, String> names = new IdentityHashMap<>();
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		List<StatementTables> statements = new ArrayList<>(report.statements().size());
		for (SlowQueryStatement statement : report.statements()) {
			Set<String> found = new LinkedHashSet<>();
			Set<String> notFound = new LinkedHashSet<>();
			Set<AmbiguousTable> ambiguous = new LinkedHashSet<>();
			List<List<String>> used = statement.maskedText() == null ? List.of()
					: SqlTableNames.find(statement.maskedText());
			for (List<String> name : used) {
				List<Table> matches = lookUp(byName, name, currentSchema(report, statement));
				String synonym = report.source() == SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST && name.size() == 1
						? DIGEST_SYNONYMS.get(name.getFirst())
						: null;
				if (synonym != null) {
					// Either name can be the one of the statement
					matches = Stream.concat(matches.stream(),
							lookUp(byName, List.of(synonym), currentSchema(report, statement)).stream()).toList();
				}
				if (matches.isEmpty()) {
					notFound.add(String.join(".", name));
				} else if (matches.size() > 1) {
					ambiguous.add(new AmbiguousTable(String.join(".", name),
							matches.stream().map(SlowQuerySchemaContext::qualifiedName).toList()));
				} else {
					Table table = matches.getFirst();
					String qualified = names.computeIfAbsent(table, SlowQuerySchemaContext::qualifiedName);
					tables.computeIfAbsent(qualified, key -> info(key, table));
					found.add(qualified);
				}
			}
			statements.add(new StatementTables(List.copyOf(found), List.copyOf(notFound), List.copyOf(ambiguous)));
		}
		return new SlowQuerySchemaContext(tables, statements);
	}

	private static void add(Map<String, List<Table>> byName, Table table) {
		if (table.getName() != null) {
			byName.computeIfAbsent(key(table.getName()), key -> new ArrayList<>()).add(table);
		}
	}

	/** The schema of names without one, when the source records it. */
	private static String currentSchema(SlowQueryReport report, SlowQueryStatement statement) {
		if (statement.schema() != null) {
			return statement.schema();
		}
		return switch (report.source()) {
		case PG_STAT_STATEMENTS, V_SQL -> null;
		case QUERY_STORE -> statement.module() != null ? statement.module().schemaName() : null;
		// MySQL and its relatives, where a database is a schema
		default -> report.databaseIdentity().databaseName();
		};
	}

	private static List<Table> lookUp(Map<String, List<Table>> byName, List<String> name, String currentSchema) {
		String table = name.getLast();
		String schema = name.size() > 1 ? emptyToNull(name.get(name.size() - 2)) : null;
		String catalog = name.size() > 2 ? emptyToNull(name.get(name.size() - 3)) : null;
		List<Table> matches = byName.getOrDefault(key(table), List.of()).stream()
				.filter(t -> matches(t.getSchemaName(), schema) && matches(t.getCatalogName(), catalog)).toList();
		if (matches.size() > 1 && schema == null && currentSchema != null) {
			matches = prefer(matches, t -> currentSchema.equalsIgnoreCase(t.getSchemaName()));
		}
		// Names that differ in case only
		if (matches.size() > 1) {
			matches = prefer(matches, t -> table.equals(t.getName()));
		}
		return matches;
	}

	private static List<Table> prefer(List<Table> tables, java.util.function.Predicate<Table> condition) {
		List<Table> preferred = tables.stream().filter(condition).toList();
		return preferred.isEmpty() ? tables : preferred;
	}

	private static boolean matches(String actual, String expected) {
		return actual == null || expected == null || actual.equalsIgnoreCase(expected);
	}

	private static TableInfo info(String name, Table table) {
		String type = table instanceof Mview ? "MATERIALIZED_VIEW" : table instanceof View ? "VIEW" : "TABLE";
		UniqueConstraint primaryKey = table.getPrimaryKeyConstraint();
		List<IndexInfo> indexes = new ArrayList<>();
		Set<String> indexNames = new LinkedHashSet<>();
		if (primaryKey != null && primaryKey.getName() != null) {
			indexNames.add(key(primaryKey.getName()));
		}
		for (Index index : table.getIndexes()) {
			if (index.getName() == null || indexNames.add(key(index.getName()))) {
				indexes.add(new IndexInfo(index.getName(), index.isUnique(), columns(index.getColumns())));
			}
		}
		for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			if (!constraint.isPrimaryKey()
					&& (constraint.getName() == null || indexNames.add(key(constraint.getName())))) {
				indexes.add(new IndexInfo(constraint.getName(), true, columns(constraint.getColumns())));
			}
		}
		Partitioning partitioning = table.getPartitioning();
		List<String> partitionKey = partitioning == null ? List.of() : columns(partitioning.getPartitioningColumns());
		return new TableInfo(name, type, table instanceof View ? null : rows(table),
				primaryKey == null ? List.of() : columns(primaryKey.getColumns()), List.copyOf(indexes),
				partitioning == null || partitionKey.isEmpty() || partitioning.getPartitioningType() == null ? null
						: partitioning.getPartitioningType().toString(),
				partitionKey);
	}

	private static List<String> columns(Iterable<ReferenceColumn> columns) {
		List<String> result = new ArrayList<>();
		for (ReferenceColumn column : columns) {
			result.add(column.getName());
		}
		return List.copyOf(result);
	}

	/** Some databases record rows for the partitions only. */
	private static Long rows(Table table) {
		Long own = Statistics.ROWS.getValue(table);
		Partitioning partitioning = table.getPartitioning();
		if (partitioning != null && (own == null || own <= 0)) {
			Long sum = null;
			for (Partition partition : partitioning.getPartitions()) {
				sum = add(sum, Statistics.ROWS.getValue(partition));
			}
			if (sum == null) {
				for (Table partition : partitioning.getPartitionTables()) {
					sum = add(sum, rows(partition));
				}
			}
			own = sum != null ? sum : own;
		}
		return own != null && own < 0 ? null : own;
	}

	private static Long add(Long sum, Long value) {
		return value == null || value < 0 ? sum : Long.valueOf(sum == null ? value : sum + value);
	}

	private static String qualifiedName(Table table) {
		return table.getSchemaName() == null || table.getSchemaName().isEmpty() ? table.getName()
				: table.getSchemaName() + "." + table.getName();
	}

	private static String emptyToNull(String value) {
		return value.isEmpty() ? null : value;
	}

	private static String key(String name) {
		return name.toLowerCase(Locale.ROOT);
	}
}
