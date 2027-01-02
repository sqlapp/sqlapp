/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PublicSynonym;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;

/**
 * Row counts, indexes and partition keys of the tables that reported statements
 * use, taken from a Schema model. Synonyms are followed, and for a view the tables
 * behind it are found in its definition. A name that the model does not have, or has
 * more than once, is reported as such and never guessed.
 *
 * @param tables     tables of all statements, and those behind their views, by qualified
 *                   name in the order of the statements
 * @param statements tables of each statement, in the order of the report
 */
public record SlowQuerySchemaContext(Map<String, TableInfo> tables, List<StatementTables> statements) {

	/**
	 * @param tables    qualified names, keys of {@link SlowQuerySchemaContext#tables()}
	 * @param notFound  names that the schema does not have, such as system views,
	 *                  temporary tables and tables of other databases
	 * @param ambiguous names without a schema that several schemas have
	 * @param synonyms  names of the statement that are synonyms, with the name of the
	 *                  table that they stand for. The table can be one of
	 *                  {@code tables}, or be missing in the schema
	 */
	public record StatementTables(List<String> tables, List<String> notFound, List<AmbiguousTable> ambiguous,
			Map<String, String> synonyms) {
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
	 * @param baseTables    for a view the tables that it reads, also through other
	 *                      views and synonyms, as keys of
	 *                      {@link SlowQuerySchemaContext#tables()}. {@code null} when the
	 *                      schema has no readable definition of the view. A nested view
	 *                      without one is listed itself. Empty for other types
	 * @param baseTablesNotFound names in the definition of the view that the schema does
	 *                      not have, or has more than once
	 */
	public record TableInfo(String name, String type, Long rows, List<String> primaryKey, List<IndexInfo> indexes,
			String partitionType, List<String> partitionKey, List<String> baseTables,
			List<String> baseTablesNotFound) {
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
		Names names = new Names(report.source(), catalog);
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		List<StatementTables> statements = new ArrayList<>(report.statements().size());
		for (SlowQueryStatement statement : report.statements()) {
			Set<String> found = new LinkedHashSet<>();
			Set<String> notFound = new LinkedHashSet<>();
			Set<AmbiguousTable> ambiguous = new LinkedHashSet<>();
			Map<String, String> synonyms = new LinkedHashMap<>();
			List<List<String>> used = statement.maskedText() == null ? List.of()
					: SqlTableNames.find(statement.maskedText());
			for (List<String> name : used) {
				String text = String.join(".", name);
				List<Target> targets = names.resolve(name, currentSchema(report, statement), true);
				if (targets.size() > 1) {
					ambiguous.add(new AmbiguousTable(text, targets.stream().map(Target::name).toList()));
					continue;
				}
				Target target = targets.isEmpty() ? null : targets.getFirst();
				if (target != null && target.synonym()) {
					synonyms.put(text, target.name());
				}
				if (target == null || target.table() == null) {
					notFound.add(text);
				} else {
					addInfo(tables, target.table(), names);
					found.add(target.name());
				}
			}
			statements.add(new StatementTables(List.copyOf(found), List.copyOf(notFound), List.copyOf(ambiguous),
					java.util.Collections.unmodifiableMap(synonyms)));
		}
		return new SlowQuerySchemaContext(tables, statements);
	}

	private static void addInfo(Map<String, TableInfo> tables, Table table, Names names) {
		String name = qualifiedName(table);
		if (tables.containsKey(name)) {
			return;
		}
		BaseTables base = table instanceof View ? names.baseTables(table) : BaseTables.NONE;
		tables.put(name, info(name, table, base));
		if (base != null) {
			base.tables().values().forEach(baseTable -> addInfo(tables, baseTable, names));
		}
	}

	/** The schema of names without one, when the source records it. */
	private static String currentSchema(SlowQueryReport report, SlowQueryStatement statement) {
		if (statement.schema() != null) {
			return statement.schema();
		}
		return switch (report.source()) {
		case PG_STAT_STATEMENTS, V_SQL, H2_QUERY_STATISTICS -> null;
		case QUERY_STORE -> statement.module() != null ? statement.module().schemaName() : null;
		// MySQL and its relatives, where a database is a schema
		default -> report.databaseIdentity().databaseName();
		};
	}

	/**
	 * What a name stands for.
	 *
	 * @param name    qualified name of the table
	 * @param table   {@code null} when a synonym leads to a table that the schema does
	 *                not have
	 * @param synonym whether a synonym led to the table
	 */
	private record Target(String name, Table table, boolean synonym) {
	}

	/** The tables behind a view by qualified name, and names in its definition that are not resolved. */
	private record BaseTables(Map<String, Table> tables, Set<String> notFound) {
		static final BaseTables NONE = new BaseTables(Map.of(), Set.of());
	}

	/** Tables, views and synonyms of the catalog by name. */
	private static final class Names {
		/** Everything before the query in the DDL of a view. */
		private static final Pattern VIEW_HEADER = Pattern.compile("^\\s*(?:CREATE|ALTER)\\b.*?\\sAS\\b",
				Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

		private final SlowQuerySource source;
		private final Map<String, List<AbstractSchemaObject<?>>> byName = new HashMap<>();
		private final Map<String, PublicSynonym> publicSynonyms = new HashMap<>();
		/** A view that is being read has the value {@code null}. */
		private final Map<Table, BaseTables> baseTables = new IdentityHashMap<>();

		Names(SlowQuerySource source, Catalog catalog) {
			this.source = source;
			for (Schema schema : catalog.getSchemas()) {
				// Earlier exports of MySQL have each view as a table as well
				schema.getTables().stream().filter(table -> schema.getViews().get(table.getName()) == null)
						.forEach(this::add);
				schema.getViews().forEach(this::add);
				schema.getMaterializedViews().forEach(this::add);
				schema.getSynonyms().forEach(this::add);
			}
			catalog.getPublicSynonyms().forEach(synonym -> publicSynonyms.put(key(synonym.getName()), synonym));
		}

		private void add(AbstractSchemaObject<?> object) {
			if (object.getName() != null) {
				byName.computeIfAbsent(key(object.getName()), key -> new ArrayList<>()).add(object);
			}
		}

		/** Empty when the name is not in the schema; several values when it is ambiguous. */
		List<Target> resolve(List<String> name, String currentSchema, boolean statementText) {
			List<AbstractSchemaObject<?>> matches = lookUp(name, currentSchema);
			String digestSynonym = statementText && source == SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST
					&& name.size() == 1 ? DIGEST_SYNONYMS.get(name.getFirst()) : null;
			if (digestSynonym != null) {
				// Either name can be the one of the statement
				matches = new ArrayList<>(matches);
				matches.addAll(lookUp(List.of(digestSynonym), currentSchema));
			}
			PublicSynonym publicSynonym = name.size() == 1 ? publicSynonyms.get(key(name.getFirst())) : null;
			List<Target> targets = new ArrayList<>();
			// A public synonym comes after the objects of the current schema and before those of
			// other schemas, which need their schema name
			if (publicSynonym == null || currentSchema == null
					|| matches.stream().anyMatch(o -> currentSchema.equalsIgnoreCase(o.getSchemaName()))) {
				matches.forEach(match -> targets.add(target(match)));
			}
			if (publicSynonym != null && (currentSchema == null || targets.isEmpty())) {
				targets.add(follow(publicSynonym.getObjectSchemaName(), publicSynonym.getObjectName(),
						publicSynonym.getDbLinkName(), null, new HashSet<>()));
			}
			// A table and a synonym of it are not ambiguous
			Map<String, Target> distinct = new LinkedHashMap<>();
			targets.forEach(target -> distinct.putIfAbsent(target.name(), target));
			return List.copyOf(distinct.values());
		}

		private Target target(AbstractSchemaObject<?> object) {
			return object instanceof Synonym synonym ? follow(synonym, new HashSet<>())
					: new Target(qualifiedName(object), (Table) object, false);
		}

		private Target follow(Synonym synonym, Set<String> visited) {
			return follow(synonym.getObjectSchemaName(), synonym.getObjectName(), synonym.getDbLinkName(),
					synonym.getSchemaName(), visited);
		}

		private Target follow(String schema, String object, String dbLink, String currentSchema, Set<String> visited) {
			// SQL Server records the target as one text such as [shop].[dbo].[orders]
			List<String> name = schema != null && !schema.isEmpty() ? List.of(schema, object)
					: SqlTableNames.parts(object);
			String text = String.join(".", name) + (dbLink != null && !dbLink.isEmpty() ? "@" + dbLink : "");
			Target missing = new Target(text, null, true);
			// A name with four parts is on another server
			if (dbLink != null && !dbLink.isEmpty() || name.size() > 3 || !visited.add(text)) {
				return missing;
			}
			List<AbstractSchemaObject<?>> matches = lookUp(name, currentSchema);
			if (matches.size() != 1) {
				return missing;
			}
			return matches.getFirst() instanceof Synonym next ? follow(next, visited)
					: new Target(qualifiedName(matches.getFirst()), (Table) matches.getFirst(), true);
		}

		private List<AbstractSchemaObject<?>> lookUp(List<String> name, String currentSchema) {
			String table = name.getLast();
			String schema = name.size() > 1 ? emptyToNull(name.get(name.size() - 2)) : null;
			String catalog = name.size() > 2 ? emptyToNull(name.get(name.size() - 3)) : null;
			List<AbstractSchemaObject<?>> matches = byName.getOrDefault(key(table), List.of()).stream()
					.filter(o -> matches(o.getSchemaName(), schema) && matches(o.getCatalogName(), catalog)).toList();
			if (matches.size() > 1 && schema == null && currentSchema != null) {
				matches = prefer(matches, o -> currentSchema.equalsIgnoreCase(o.getSchemaName()));
			}
			// Names that differ in case only
			if (matches.size() > 1) {
				matches = prefer(matches, o -> table.equals(o.getName()));
			}
			return matches;
		}

		/** The tables behind a view, or {@code null} when its definition is missing or not readable. */
		BaseTables baseTables(Table view) {
			if (baseTables.containsKey(view)) {
				return baseTables.get(view);
			}
			baseTables.put(view, null);
			BaseTables result = readBaseTables(view);
			baseTables.put(view, result);
			return result;
		}

		private BaseTables readBaseTables(Table view) {
			String sql = text(view.getStatement());
			if (sql.isBlank()) {
				sql = text(view.getDefinition());
			}
			// Without literals and comments, which can contain anything
			SqlLiteralMasker.Result masked = SqlLiteralMasker.mask(sql, switch (source) {
			case PG_STAT_STATEMENTS -> SqlLiteralMasker.Options.POSTGRES;
			case QUERY_STORE -> SqlLiteralMasker.Options.SQL_SERVER_QUOTED_IDENTIFIER_ON;
			case V_SQL -> SqlLiteralMasker.Options.ORACLE;
			case DB2_PACKAGE_CACHE -> SqlLiteralMasker.Options.DB2;
			case M_SQL_PLAN_CACHE -> SqlLiteralMasker.Options.SAP_HANA;
			case OPENGAUSS_UNIQUE_SQL -> SqlLiteralMasker.Options.OPENGAUSS;
			case H2_QUERY_STATISTICS -> SqlLiteralMasker.Options.H2;
			default -> SqlLiteralMasker.Options.MYSQL_DIGEST;
			});
			if (sql.isBlank() || !masked.maskable()) {
				return null;
			}
			// PostgreSQL leaves out the schema of a name by the search path, not by the view
			String currentSchema = source == SlowQuerySource.PG_STAT_STATEMENTS ? null : view.getSchemaName();
			BaseTables result = new BaseTables(new LinkedHashMap<>(), new LinkedHashSet<>());
			for (List<String> name : SqlTableNames.find(VIEW_HEADER.matcher(masked.maskedText()).replaceFirst(""))) {
				List<Target> targets = resolve(name, currentSchema, false);
				Table table = targets.size() == 1 ? targets.getFirst().table() : null;
				if (table == null) {
					result.notFound().add(targets.size() == 1 ? targets.getFirst().name() : String.join(".", name));
					continue;
				}
				BaseTables nested = table instanceof View ? baseTables(table) : null;
				if (nested == null) {
					result.tables().put(targets.getFirst().name(), table);
				} else {
					result.tables().putAll(nested.tables());
					result.notFound().addAll(nested.notFound());
				}
			}
			return result;
		}

		private static String text(List<String> lines) {
			return lines == null ? "" : String.join("\n", lines);
		}
	}

	private static List<AbstractSchemaObject<?>> prefer(List<AbstractSchemaObject<?>> objects,
			Predicate<AbstractSchemaObject<?>> condition) {
		List<AbstractSchemaObject<?>> preferred = objects.stream().filter(condition).toList();
		return preferred.isEmpty() ? objects : preferred;
	}

	private static boolean matches(String actual, String expected) {
		return actual == null || expected == null || actual.equalsIgnoreCase(expected);
	}

	private static TableInfo info(String name, Table table, BaseTables base) {
		String type = table instanceof MaterializedView ? "MATERIALIZED_VIEW" : table instanceof View ? "VIEW" : "TABLE";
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
				partitionKey, base == null ? null : List.copyOf(base.tables().keySet()),
				base == null ? List.of() : List.copyOf(base.notFound()));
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

	private static String qualifiedName(AbstractSchemaObject<?> table) {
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
