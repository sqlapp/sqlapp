/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.diagnostics.ExpressionTexts;
import dev.sqlapp.data.schemas.properties.SchemaModelProperty;
import dev.sqlapp.jdbc.client.EntityBinding.Candidate;
import dev.sqlapp.jdbc.client.EntityBinding.TableName;
import dev.sqlapp.jdbc.client.ManagedScope.ManagedSequence;
import dev.sqlapp.jdbc.client.ManagedScope.ManagedTable;
import dev.sqlapp.jdbc.client.SchemaDeclaration.NameCase;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult.Code;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult.DeclaredTable;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult.Note;

/**
 * Overlays one {@link SchemaDeclaration} on a copy of the baseline. Problems
 * are collected, so that one run reports as many of them as possible.
 */
final class SchemaDeclarationCompiler {

	/** Identity, position and audit values that a supplement never states. */
	private static final Set<SchemaModelProperty> IGNORED = Set.of(SchemaProperties.NAME, SchemaProperties.ID,
			SchemaProperties.CATALOG_NAME, SchemaProperties.SCHEMA_NAME, SchemaProperties.TABLE_NAME,
			SchemaProperties.CREATED_AT, SchemaProperties.LAST_ALTERED_AT, SchemaProperties.IDENTITY_NEXT_VALUE);

	private static final Set<DataType> NEEDS_LENGTH = Set.of(DataType.CHAR, DataType.VARCHAR, DataType.NCHAR,
			DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY, DataType.DECIMAL, DataType.NUMERIC);

	private static final Set<DataType> NEEDS_SCALE = Set.of(DataType.DECIMAL, DataType.NUMERIC);

	/**
	 * Time types whose default precision differs between databases. The Schema
	 * model keeps their fractional seconds digits in the length.
	 */
	private static final Set<DataType> FRACTIONAL_SECONDS = Set.of(DataType.TIME, DataType.TIMESTAMP,
			DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE);

	/** Java types with only one reasonable column type. */
	private static final Map<Class<?>, DataType> TYPES = Map.ofEntries(Map.entry(Byte.class, DataType.TINYINT),
			Map.entry(Short.class, DataType.SMALLINT), Map.entry(Integer.class, DataType.INT),
			Map.entry(Long.class, DataType.BIGINT), Map.entry(Float.class, DataType.REAL),
			Map.entry(Double.class, DataType.DOUBLE), Map.entry(Boolean.class, DataType.BOOLEAN),
			Map.entry(String.class, DataType.VARCHAR), Map.entry(java.math.BigDecimal.class, DataType.DECIMAL),
			Map.entry(java.time.LocalDate.class, DataType.DATE), Map.entry(java.sql.Date.class, DataType.DATE),
			Map.entry(java.time.LocalTime.class, DataType.TIME), Map.entry(java.sql.Time.class, DataType.TIME),
			Map.entry(java.time.LocalDateTime.class, DataType.TIMESTAMP),
			Map.entry(java.sql.Timestamp.class, DataType.TIMESTAMP),
			Map.entry(java.time.OffsetTime.class, DataType.TIME_WITH_TIMEZONE),
			Map.entry(java.time.OffsetDateTime.class, DataType.TIMESTAMP_WITH_TIMEZONE),
			Map.entry(java.util.UUID.class, DataType.UUID));

	/** A column as stated by Java and the supplement. */
	private static final class ColumnSpec {
		String name;
		/** Java property, or null for a column of the supplement only. */
		String property;
		Class<?> javaType;
		/** Holds only the values listed in {@link #stated}. */
		final Column values = new Column();
		final Set<SchemaModelProperty> stated = new LinkedHashSet<>();
		DataType inferred;
		JsonPropertyCodec json;
		boolean generated;
		boolean notNullByDefault;
		/** The sequence named by {@link DbGenerated#sequence()}, or null. */
		String sequence;

		void state(final SchemaModelProperty property, final Object value) {
			property.setValue(values, value);
			stated.add(property);
		}
	}

	/** A table as stated by Java and the supplement. */
	private static final class TableSpec {
		/** The Java mapping, or null for a table of the supplement only. */
		EntityMapping<?> mapping;
		String label;
		Table table;
		boolean created;
		final List<ColumnSpec> columns = new ArrayList<>();
		final Map<String, ColumnSpec> byProperty = new LinkedHashMap<>();
		final List<ColumnSpec> keys = new ArrayList<>();
		Table supplement;
		final Set<String> constraintNames = new LinkedHashSet<>();
		final Set<String> indexNames = new LinkedHashSet<>();

		List<String> columnNames() {
			return columns.stream().map(c -> c.name).toList();
		}
	}

	private final SchemaDeclaration declaration;
	private final DbCommonObject<?> baseline;
	private final ManagedScope previous;
	private final BaselineProvenance provenance;
	private final List<String> errors = new ArrayList<>();
	private final List<Note> notes = new ArrayList<>();
	private final List<TableSpec> specs = new ArrayList<>();
	private final Map<Class<?>, TableSpec> byType = new LinkedHashMap<>();
	/** Declared sequences by {@link #key(Sequence)}, in declaration order. */
	private final Map<String, SequenceSpec> sequences = new LinkedHashMap<>();
	/** {@link #baselineKey(Sequence)} of the sequences of the baseline. */
	private final Set<String> baselineSequences = new LinkedHashSet<>();
	private DbCommonObject<?> candidate;
	/** The database of the declaration, when the baseline names none. */
	private Dialect declaredDialect;

	SchemaDeclarationCompiler(final SchemaDeclaration declaration, final DbCommonObject<?> baseline,
			final ManagedScope previous, final BaselineProvenance provenance) {
		this.declaration = declaration;
		this.baseline = baseline;
		this.previous = previous;
		this.provenance = provenance;
	}

	SchemaDeclarationResult compile() {
		candidate = copy(baseline);
		try {
			return compileCandidate();
		} catch (final MappingException e) {
			// A step outside collect(): report it with what was found before.
			errors.add(e.getMessage());
			throw new SchemaDeclarationException(errors, candidate, notes);
		}
	}

	private SchemaDeclarationResult compileCandidate() {
		schemas().stream().flatMap(s -> s.getSequences().stream()).map(SchemaDeclarationCompiler::baselineKey)
				.forEach(baselineSequences::add);
		applyDatabase();
		failOnErrors();
		for (final EntityMapping<?> mapping : declaration.mappings) {
			collect(() -> declareTable(mapping));
		}
		for (final Schema schema : supplementSchemas()) {
			for (final Table table : schema.getTables()) {
				collect(() -> supplementTable(schema, table));
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			overlayTableOptions(spec);
			for (final ColumnSpec declared : spec.columns) {
				collect(() -> overlayColumn(spec, declared));
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			collect(() -> overlayKeys(spec));
		}
		for (final Schema schema : supplementSchemas()) {
			collect(() -> supplementObjects(schema));
		}
		failOnErrors();
		// After the supplements, which may state the bounds of a declared sequence.
		for (final TableSpec spec : specs) {
			if (spec.mapping != null) {
				for (final DbSequence sequence : spec.mapping.type().getAnnotationsByType(DbSequence.class)) {
					collect(() -> declareSequence(spec, sequence));
				}
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			for (final ColumnSpec column : spec.columns) {
				if (column.sequence != null) {
					collect(() -> associateSequence(spec, column));
				}
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			overlayForeignKeys(spec);
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			collect(() -> ensureVirtualForeignKeyIndexes(spec));
		}
		failOnErrors();
		noteExpressionsOnRenamedTables();
		applyDrops();
		failOnErrors();
		final ManagedScope scope = scope();
		checkRenames();
		checkBindings();
		failOnErrors();
		for (final TableSpec spec : specs) {
			if (spec.mapping == null) continue;
			final var partitioning = spec.mapping.type().getAnnotation(DbPartitioning.class);
			if (partitioning == null) continue;
			collect(() -> {
				final Column key = columns(spec, new String[] { partitioning.property() }, "@DbPartitioning").get(0);
				final Class<?> type = dev.sqlapp.data.db.maintenance.partition.PartitionKeyTypes.valueClassOf(key.getDataType());
				if (type != java.time.LocalDate.class && type != java.time.LocalDateTime.class
						&& type != java.time.OffsetDateTime.class) {
					throw invalid("@DbPartitioning of " + spec.label + " requires a date or timestamp key");
				}
				if (type == java.time.LocalDate.class
						&& partitioning.interval() == dev.sqlapp.data.db.maintenance.partition.PartitionInterval.Unit.HOUR) {
					throw invalid("@DbPartitioning of " + spec.label + " requires a timestamp key for HOUR");
				}
			});
		}
		failOnErrors();
		final var result = new SchemaDeclarationResult(candidate, scope, declaredTables(), notes);
		collect(() -> result.partitionPolicies());
		failOnErrors();
		return result;
	}

	private List<DeclaredTable> declaredTables() {
		return byType.entrySet().stream().map(entry -> {
			final Map<String, String> columns = new LinkedHashMap<>();
			entry.getValue().byProperty.forEach((property, column) -> columns.put(property, column.name));
			final Table table = entry.getValue().table;
			return new DeclaredTable(entry.getKey(), table.getCatalogName(), table.getSchemaName(), table.getName(),
					columns);
		}).toList();
	}

	private void failOnErrors() {
		if (!errors.isEmpty()) {
			throw new SchemaDeclarationException(errors, candidate, notes);
		}
	}

	private void collect(final Runnable step) {
		try {
			step.run();
		} catch (final MappingException e) {
			errors.add(e.getMessage());
		}
	}

	private static MappingException invalid(final String message) {
		return new MappingException(message);
	}

	private void note(final Code code, final String object, final String message) {
		notes.add(new Note(code, object, message));
	}

	// ---- schemas and tables
	// ------------------------------------------------------

	private static DbCommonObject<?> copy(final DbCommonObject<?> baseline) {
		// Separate returns on purpose: one switch expression makes javac compute the
		// common supertype of these types, which does not finish.
		if (baseline == null) {
			return new Catalog();
		}
		if (baseline instanceof final Catalog catalog) {
			return catalog.clone();
		}
		if (baseline instanceof final Schema schema) {
			return schema.clone();
		}
		if (baseline instanceof final SchemaCollection schemas) {
			return (SchemaCollection) schemas.clone();
		}
		throw new SchemaDeclarationException(List.of("The baseline must be a Catalog, a Schema or a"
				+ " SchemaCollection, not " + baseline.getClass().getSimpleName()));
	}

	private List<Schema> schemas() {
		return switch (candidate) {
		case final Catalog catalog -> new ArrayList<>(catalog.getSchemas());
		case final Schema schema -> List.of(schema);
		default -> new ArrayList<>((SchemaCollection) candidate);
		};
	}

	private List<Table> tables() {
		return schemas().stream().flatMap(s -> s.getTables().stream()).toList();
	}

	private List<Schema> supplementSchemas() {
		return declaration.supplements.stream()
				.flatMap(s -> s instanceof final Catalog catalog ? catalog.getSchemas().stream()
						: java.util.stream.Stream.of((Schema) s))
				.toList();
	}

	/** The database named by the candidate, or null. */
	private Dialect dialect() {
		if (candidate instanceof final Catalog catalog && catalog.getProductName() != null) {
			return catalog.getDialect();
		}
		return schemas().stream().filter(s -> s.getProductName() != null).map(Schema::getDialect)
				.filter(Objects::nonNull).findFirst().orElse(declaredDialect);
	}

	private void applyDatabase() {
		if (declaration.productName == null) {
			return;
		}
		final Dialect dialect = DialectResolver.getInstance().getDialect(declaration.productName,
				declaration.productMajorVersion, declaration.productMinorVersion);
		if (dialect == null || dialect.getClass() == Dialect.class) {
			errors.add("No dialect for database " + declaration.productName + " " + declaration.productMajorVersion
					+ "; add its dialect module to the class path");
			return;
		}
		final Dialect current = dialect();
		if (current != null) {
			if (!current.getClass().equals(dialect.getClass())) {
				errors.add("The baseline is a " + current + " schema but the declaration names " + dialect
						+ "; remove the database setting or use the matching baseline");
			}
			return;
		}
		declaredDialect = dialect;
		if (candidate instanceof final Catalog catalog) {
			catalog.setProductName(declaration.productName).setProductMajorVersion(declaration.productMajorVersion)
					.setProductMinorVersion(declaration.productMinorVersion).setDialect(dialect);
		} else {
			schemas().forEach(this::setDatabase);
		}
	}

	private void setDatabase(final Schema schema) {
		schema.setProductName(declaration.productName).setProductMajorVersion(declaration.productMajorVersion)
				.setProductMinorVersion(declaration.productMinorVersion).setDialect(declaredDialect);
	}

	private String convention(final String name) {
		final String snake = EntityBinding.snakeCase(name);
		return declaration.nameCase == NameCase.UPPER ? snake.toUpperCase(Locale.ROOT) : snake;
	}

	private void declareTable(final EntityMapping<?> mapping) {
		final TableName stated = TableName.of(mapping);
		final String simpleName = mapping.type().getSimpleName();
		final TableSpec spec = resolveTable(
				stated.name() != null ? List.of(stated.name())
						: List.of(EntityBinding.snakeCase(simpleName), simpleName),
				stated.name() != null ? stated.name() : convention(simpleName), stated.schema(), stated.catalog(),
				mapping.type().getName());
		spec.mapping = mapping;
		byType.put(mapping.type(), spec);
		declareColumns(spec);
	}

	private TableSpec resolveTable(final List<String> names, final String newName, final String schemaName,
			final String catalogName, final String label) {
		final String schema = schemaName != null ? schemaName : declaration.defaultSchema;
		final TableSpec spec = new TableSpec();
		spec.label = label;
		for (final String name : names) {
			spec.table = EntityBinding.findTable(tables(), name, schema, catalogName, label);
			if (spec.table != null) {
				break;
			}
		}
		if (spec.table == null) {
			spec.table = new Table(newName);
			targetSchema(schema, catalogName, label).getTables().add(spec.table);
			spec.created = true;
		}
		final TableSpec other = spec(spec.table);
		if (other != null) {
			throw invalid(label + " and " + other.label + " declare the same table " + name(spec.table));
		}
		specs.add(spec);
		if (!spec.created) {
			applyRenames(spec.table);
		}
		return spec;
	}

	private Schema targetSchema(final String name, final String catalogName, final String label) {
		final List<Schema> schemas = schemas();
		if (catalogName != null && candidate instanceof final Catalog catalog) {
			if (catalog.getName() != null && !catalogName.equalsIgnoreCase(catalog.getName())) {
				throw invalid(
						label + " names catalog " + catalogName + " but the schema is of catalog " + catalog.getName());
			}
			if (catalog.getName() == null) {
				catalog.setName(catalogName);
			}
		}
		if (name == null) {
			if (schemas.size() == 1) {
				return schemas.get(0);
			}
			if (schemas.size() > 1) {
				throw invalid(label + " is new and there are several schemas "
						+ schemas.stream().map(Schema::getName).toList()
						+ "; name one with @DbTable(schema = ...) or the default schema");
			}
		} else {
			for (final Predicate<String> match : List.<Predicate<String>>of(name::equals, name::equalsIgnoreCase)) {
				final List<Schema> found = schemas.stream().filter(s -> match.test(s.getName())).toList();
				if (found.size() == 1) {
					return found.get(0);
				}
				if (found.size() > 1) {
					throw invalid(label + " names schema " + name + ", which is ambiguous: "
							+ found.stream().map(Schema::getName).toList());
				}
			}
		}
		final Schema created = name == null ? new Schema() : new Schema(name);
		if (candidate instanceof final Catalog catalog) {
			if (catalogName != null && catalog.getName() == null) {
				catalog.setName(catalogName);
			}
			catalog.getSchemas().add(created);
		} else if (candidate instanceof final SchemaCollection collection) {
			if (declaredDialect != null) {
				setDatabase(created);
			}
			collection.add(created);
		} else {
			throw invalid(label + " names schema " + name + " but the baseline is the single schema "
					+ ((Schema) candidate).getName());
		}
		return created;
	}

	private static String name(final Table table) {
		return (table.getCatalogName() == null ? "" : table.getCatalogName() + ".")
				+ (table.getSchemaName() == null ? "" : table.getSchemaName() + ".") + table.getName();
	}

	/** Renames in place, so that the column keeps its attributes and position. */
	private void applyRenames(final Table table) {
		for (final ColumnRenameDeclaration rename : declaration.renames.forTable(table)) {
			final Column from = table.getColumns().get(rename.from());
			if (from != null && table.getColumns().get(rename.to()) == null) {
				from.setName(rename.to());
			}
		}
	}

	// ---- Java columns
	// --------------------------------------------------------------

	private void declareColumns(final TableSpec spec) {
		final EntityMapping<?> mapping = spec.mapping;
		final Map<ColumnSpec, Integer> keyOrder = new LinkedHashMap<>();
		final List<Candidate> candidates = EntityBinding.candidates(mapping.type());
		final Map<String, AuditValues.Audit> audits = new LinkedHashMap<>();
		collect(() -> audits.putAll(AuditValues.roles(mapping, candidates)));
		for (final Candidate property : candidates) {
			collect(() -> JsonPropertyCodec.checkRole(mapping, property, audits.containsKey(property.name())));
			if (property.isExcluded(mapping) || property.isChildren(mapping)) {
				continue;
			}
			final AuditValues.Audit audit = audits.get(property.name());
			if (audit != null && !audit.application()) {
				note(Code.DATABASE_AUDIT_VALUE, spec.label + "." + property.name(), audit.role().label()
						+ " is set by the database; create its default or trigger, the declaration creates neither");
			}
			collect(() -> {
				final ColumnSpec column = declareColumn(spec, property);
				if (contains(spec.columnNames(), column.name)) {
					throw invalid("Column " + column.name + " is declared by more than one property of " + spec.label);
				}
				spec.columns.add(column);
				spec.byProperty.put(property.name(), column);
				if (property.isId(mapping)) {
					if (column.stated.contains(SchemaProperties.NOT_NULL) && !column.values.isNotNull()) {
						throw invalid(spec.label + "." + property.name() + " is a primary-key property and cannot be"
								+ " nullable");
					}
					column.notNullByDefault = true;
					final DbId id = property.element().getAnnotation(DbId.class);
					// Like the other settings, the order of id(...) overrides the annotations.
					final int position = List.copyOf(mapping.ids()).indexOf(property.name());
					keyOrder.put(column,
							position >= 0 ? position : mapping.ids().size() + (id == null ? 0 : id.order()));
				}
			});
		}
		keyOrder.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> spec.keys.add(e.getKey()));
	}

	private ColumnSpec declareColumn(final TableSpec spec, final Candidate property) {
		final String label = spec.label + "." + property.name();
		final String stated = property.statedColumn(spec.mapping);
		Column existing = null;
		for (final String name : stated != null ? List.of(stated)
				: List.of(property.name(), EntityBinding.snakeCase(property.name()))) {
			existing = EntityBinding.findColumn(spec.table, name, label);
			if (existing != null) {
				break;
			}
		}
		final ColumnSpec column = new ColumnSpec();
		column.name = existing != null ? existing.getName() : stated != null ? stated : convention(property.name());
		column.property = property.name();
		column.javaType = EntityBinding.boxed(property.type());
		column.json = JsonPropertyCodec.of(spec.mapping.type(), property.name(), property.element(),
				spec.mapping.jsonProperties().get(property.name()));
		column.inferred = column.json == null ? TYPES.get(column.javaType) : null;
		column.generated = property.isGenerated(spec.mapping);
		column.notNullByDefault = property.type().isPrimitive();
		final DbColumn ddl = property.element().getAnnotation(DbColumn.class);
		if (ddl != null) {
			stateDetails(column, ddl, label);
			if (property.type().isPrimitive() && ddl.nullable() == DbNullability.NULLABLE) {
				throw invalid(label + " is primitive and cannot read a NULL; use " + column.javaType.getSimpleName()
						+ " for a nullable column");
			}
		}
		final DbGenerated generated = property.element().getAnnotation(DbGenerated.class);
		if (generated != null && generated.identity()) {
			column.state(SchemaProperties.IDENTITY, true);
		}
		if (generated != null && !generated.sequence().isEmpty()) {
			if (generated.identity()) {
				throw invalid(label + " states both identity and sequence " + generated.sequence() + "; use one");
			}
			final String[] parts = generated.sequence().split("\\.", -1);
			if (parts.length > 2 || Arrays.stream(parts).anyMatch(String::isBlank)) {
				throw invalid(label + " names sequence " + generated.sequence() + "; use NAME or SCHEMA.NAME");
			}
			column.sequence = generated.sequence();
			column.state(SchemaProperties.SEQUENCE_NAME, parts[parts.length - 1]);
			column.state(SchemaProperties.SEQUENCE_SCHEMA_NAME, parts.length == 2 ? parts[0] : null);
		}
		return column;
	}

	private void stateDetails(final ColumnSpec column, final DbColumn ddl, final String label) {
		if (!ddl.typeName().isEmpty()) {
			stateTypeName(column, ddl, label);
		} else if (ddl.type() != DataType.OTHER) {
			column.state(SchemaProperties.DATA_TYPE, ddl.type());
		}
		if (ddl.length() >= 0) {
			column.state(SchemaProperties.LENGTH, ddl.length());
		}
		if (ddl.scale() >= 0) {
			column.state(SchemaProperties.SCALE, ddl.scale());
		}
		if (ddl.nullable() != DbNullability.UNSPECIFIED) {
			column.state(SchemaProperties.NOT_NULL, ddl.nullable() == DbNullability.NOT_NULL);
		}
		if (ddl.noDefault() && !ddl.defaultValue().isEmpty()) {
			throw invalid(label + " states both noDefault and a defaultValue");
		}
		if (ddl.noDefault()) {
			column.state(SchemaProperties.DEFAULT_VALUE, null);
		} else if (!ddl.defaultValue().isEmpty()) {
			column.state(SchemaProperties.DEFAULT_VALUE, ddl.defaultValue());
		}
		if (!ddl.remarks().isEmpty()) {
			column.state(SchemaProperties.REMARKS, ddl.remarks());
		}
	}

	private void stateTypeName(final ColumnSpec column, final DbColumn ddl, final String label) {
		if (ddl.type() != DataType.OTHER) {
			throw invalid(label + " states both type and typeName; use one");
		}
		final Dialect dialect = dialect();
		if (dialect == null) {
			throw invalid(label + " uses typeName " + ddl.typeName()
					+ ", which needs a database: use a baseline that names it, or name the database");
		}
		final Column resolved = new Column();
		if (!dialect.setDbType(ddl.typeName(), ddl.length() < 0 ? null : ddl.length(),
				ddl.scale() < 0 ? null : ddl.scale(), resolved)) {
			throw invalid(label + ": " + dialect + " does not know the type " + ddl.typeName()
					+ "; describe the column in the supplemental Schema");
		}
		if (ddl.typeName().indexOf('(') >= 0) {
			// The numbers inside the type name, for example varchar(50) or timestamp(3).
			final boolean seconds = hasFractionalSeconds(resolved.getDataType());
			if (resolved.getLength() != null && ddl.length() < 0 && !(seconds && ddl.scale() >= 0)) {
				column.state(SchemaProperties.LENGTH, resolved.getLength());
			}
			if (resolved.getScale() != null && ddl.scale() < 0 && !seconds) {
				column.state(SchemaProperties.SCALE, resolved.getScale());
			}
		}
		column.state(SchemaProperties.DATA_TYPE, resolved.getDataType());
		if (resolved.getDataTypeName() != null) {
			column.state(SchemaProperties.DATA_TYPE_NAME, resolved.getDataTypeName());
		}
	}

	// ---- supplement
	// ------------------------------------------------------------------

	private void supplementTable(final Schema schema, final Table supplement) {
		final String label = "Supplement table " + name(supplement);
		final String schemaName = schema.getName();
		final Table known = EntityBinding.findTable(specs.stream().map(s -> s.table).toList(), supplement.getName(),
				schemaName, null, label);
		final TableSpec spec = known != null ? spec(known)
				: resolveTable(List.of(supplement.getName()), supplement.getName(), schemaName, null, label);
		if (spec.supplement != null) {
			throw invalid("More than one supplement describes table " + name(spec.table));
		}
		spec.supplement = supplement;
		for (final Column column : supplement.getColumns()) {
			supplementColumn(spec, column);
		}
	}

	private void supplementColumn(final TableSpec spec, final Column supplement) {
		final String label = name(spec.table) + "." + supplement.getName();
		ColumnSpec column = spec.columns.stream().filter(c -> c.name.equals(supplement.getName())).findFirst()
				.orElseGet(() -> spec.columns.stream().filter(c -> c.name.equalsIgnoreCase(supplement.getName()))
						.findFirst().orElse(null));
		if (column == null) {
			column = new ColumnSpec();
			final Column existing = EntityBinding.findColumn(spec.table, supplement.getName(), label);
			column.name = existing != null ? existing.getName() : supplement.getName();
			spec.columns.add(column);
		}
		final Column unset = new Column();
		for (final SchemaModelProperty property : SchemaUtils.getAllSchemaProperties(Column.class)) {
			if (IGNORED.contains(property) || !property.isSetterInstanceof(unset)) {
				continue;
			}
			final Object value = property.getValue(supplement);
			if (Objects.equals(value, property.getValue(unset))) {
				continue;
			}
			if (!column.stated.contains(property)) {
				column.state(property, property.getCloneValue(supplement));
			} else if (!Objects.equals(value, property.getValue(column.values))) {
				errors.add("Conflict on " + label + ": Java states " + property.getLabel() + " "
						+ property.getValue(column.values) + " but the supplement states " + value);
			}
		}
	}

	private void overlayTableOptions(final TableSpec spec) {
		final DbTable annotation = spec.mapping == null ? null : spec.mapping.type().getAnnotation(DbTable.class);
		final String remarks = annotation == null || annotation.remarks().isEmpty() ? null : annotation.remarks();
		if (remarks != null) {
			spec.table.setRemarks(remarks);
		}
		if (spec.supplement == null) {
			return;
		}
		if (remarks != null && spec.supplement.getRemarks() != null && !remarks.equals(spec.supplement.getRemarks())) {
			errors.add("Conflict on " + name(spec.table) + ": Java and the supplement state different remarks");
		}
		final Table unset = new Table();
		for (final SchemaModelProperty property : SchemaUtils.getAllSchemaProperties(Table.class)) {
			if (IGNORED.contains(property) || !property.isSetterInstanceof(unset)) {
				continue;
			}
			final Object value = property.getValue(spec.supplement);
			if (value != spec.supplement.getColumns() && value != spec.supplement.getConstraints()
					&& value != spec.supplement.getIndexes() && value != spec.supplement.getRows()
					&& !Objects.equals(value, property.getValue(unset))) {
				property.setValue(spec.table, property.getCloneValue(spec.supplement));
			}
		}
	}

	/** Adds or replaces whole objects other than tables, such as views. */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	private void supplementObjects(final Schema supplement) {
		for (final SchemaModelProperty property : SchemaUtils.getSchemaObjectProperties(Schema.class)) {
			if (!(property.getValue(supplement) instanceof final AbstractDbObjectCollection source) || source.isEmpty()
					|| source == (Object) supplement.getTables()) {
				continue;
			}
			final Schema target = targetSchema(
					supplement.getName() != null ? supplement.getName() : declaration.defaultSchema, null,
					"The supplemental Schema");
			final AbstractDbObjectCollection collection = (AbstractDbObjectCollection) property.getValue(target);
			for (final Object object : source) {
				final AbstractDbObject<?> copy = ((AbstractDbObject<?>) object).clone();
				final Object existing = collection.find((Object) copy);
				if (existing != null) {
					if (existing.equals(copy)) {
						continue;
					}
					collection.remove(existing);
					note(Code.REPLACED_BY_SUPPLEMENT, property.getLabel(), "Replaced by " + copy);
				}
				collection.add(copy);
			}
		}
	}

	// ---- overlay
	// ----------------------------------------------------------------------

	private void overlayColumn(final TableSpec spec, final ColumnSpec declared) {
		final String label = name(spec.table) + "." + declared.name
				+ (declared.property == null ? "" : " (" + spec.label + "." + declared.property + ")");
		Column column = spec.table.getColumns().get(declared.name);
		final boolean created = column == null;
		if (created) {
			column = new Column(declared.name);
			column.setNotNull(declared.notNullByDefault);
			spec.table.getColumns().add(column);
		}
		final DataType before = column.getDataType();
		final boolean typeStated = declared.stated.contains(SchemaProperties.DATA_TYPE);
		final DataType type = typeStated ? declared.values.getDataType() : created ? declared.inferred : before;
		final boolean typeChanged = created || type != before;
		if (typeChanged) {
			column.setLength((Number) null);
			column.setOctetLength((Number) null);
			column.setScale((Number) null);
			SchemaProperties.DATA_TYPE_NAME.setValue(column, null);
			column.setDataType(type);
		}
		if (declared.stated.contains(SchemaProperties.LENGTH)
				&& !Objects.equals(column.getLength(), declared.values.getLength())) {
			// The byte length of the old size does not describe the new one.
			column.setOctetLength((Number) null);
		}
		for (final SchemaModelProperty property : declared.stated) {
			property.setValue(column, property.getCloneValue(declared.values));
		}
		if (declared.json != null) {
			declared.json.checkColumn(column);
		}
		if (created && column.isIdentity() && column.getIdentityGenerationType() == null && dialect() != null
				&& "db2".equalsIgnoreCase(dialect().getSimpleName())) {
			column.setIdentityGenerationType(dev.sqlapp.data.schemas.IdentityGenerationType.ByDefault);
		}
		if (hasFractionalSeconds(column.getDataType()) && declared.stated.contains(SchemaProperties.SCALE)) {
			final Number digits = declared.values.getScale();
			if (digits != null) {
				if (declared.stated.contains(SchemaProperties.LENGTH) && declared.values.getLength() != null
						&& declared.values.getLength().longValue() != digits.longValue()) {
					throw invalid(label + " states different fractional seconds digits as length "
							+ declared.values.getLength() + " and scale " + digits + "; state only the scale");
				}
				column.setLength(digits.longValue());
			}
			column.setScale((Number) null);
		}
		if (typeChanged) {
			requireCompleteType(label, declared, column);
		} else {
			noteUnstated(label, declared, column, typeStated);
		}
		if (created && declared.generated && !column.isIdentity() && column.getDefaultValue() == null
				&& column.getSequenceName() == null && column.getFormula() == null && !hasTrigger(spec)) {
			throw invalid(label + " is marked as generated but nothing generates it: state"
					+ " @DbGenerated(identity = true), a defaultValue, or a sequence, formula or trigger in the"
					+ " supplemental Schema");
		}
	}

	private static boolean hasFractionalSeconds(final DataType type) {
		return type != null && FRACTIONAL_SECONDS.contains(type);
	}

	private boolean hasTrigger(final TableSpec spec) {
		return supplementSchemas().stream().flatMap(s -> s.getTriggers().stream())
				.anyMatch(t -> spec.table.getName().equalsIgnoreCase(t.getTableName()));
	}

	private static void requireCompleteType(final String label, final ColumnSpec declared, final Column column) {
		final DataType type = column.getDataType();
		if (type == null && column.getDomainName() == null) {
			throw invalid(label + " has no column type"
					+ (declared.javaType == null ? ""
							: ": " + declared.javaType.getSimpleName() + " does not determine one")
					+ "; state @DbColumn(type = ...) or the type in the supplemental Schema");
		}
		final List<String> missing = new ArrayList<>();
		if (type != null && NEEDS_LENGTH.contains(type) && column.getLength() == null) {
			missing.add("length");
		}
		if (type != null && NEEDS_SCALE.contains(type) && column.getScale() == null) {
			missing.add("scale");
		}
		if (hasFractionalSeconds(type) && column.getLength() == null) {
			missing.add("scale (fractional seconds digits)");
		}
		if (!missing.isEmpty()) {
			throw invalid(label + " needs " + String.join(" and ", missing) + " for type " + type
					+ "; state it in @DbColumn or in the supplemental Schema");
		}
	}

	/** Reports where Java suggests something else than the preserved column. */
	private void noteUnstated(final String label, final ColumnSpec declared, final Column column,
			final boolean typeStated) {
		if (declared.property == null) {
			return;
		}
		if (!typeStated && declared.inferred != null && declared.inferred != column.getDataType()) {
			note(Code.KEPT_FROM_BASELINE, label, "The column stays " + column.getDataType()
					+ "; the Java type suggests " + declared.inferred + ". State @DbColumn(type = ...) to change it");
		}
		if (!declared.stated.contains(SchemaProperties.NOT_NULL) && declared.notNullByDefault != column.isNotNull()) {
			note(Code.KEPT_FROM_BASELINE, label, "The column stays " + (column.isNotNull() ? "NOT NULL" : "nullable")
					+ ". State @DbColumn(nullable = ...) to change it");
		}
		if (!declared.stated.contains(SchemaProperties.DEFAULT_VALUE) && column.getDefaultValue() != null) {
			note(Code.KEPT_FROM_BASELINE, label, "The column keeps the default " + column.getDefaultValue()
					+ ". State @DbColumn(noDefault = true) to remove it");
		}
	}

	private static List<Column> columns(final TableSpec spec, final String[] properties, final String what) {
		if (properties.length == 0) {
			throw invalid(what + " of " + spec.label + " names no properties");
		}
		if (new LinkedHashSet<>(Arrays.asList(properties)).size() != properties.length) {
			throw invalid(what + " of " + spec.label + " names a property twice: " + Arrays.toString(properties));
		}
		return Arrays.stream(properties).map(property -> {
			final ColumnSpec column = spec.byProperty.get(property);
			if (column == null) {
				throw invalid(what + " of " + spec.label + " names unknown or unmapped property " + property);
			}
			return spec.table.getColumns().get(column.name);
		}).toList();
	}

	private static List<String> names(final Iterable<ReferenceColumn> columns) {
		final List<String> names = new ArrayList<>();
		columns.forEach(c -> names.add(c.getName()));
		return names;
	}

	private static List<String> columnNames(final List<Column> columns) {
		return columns.stream().map(Column::getName).toList();
	}

	private static Constraint constraint(final Table table, final String name) {
		return name == null ? null
				: table.getConstraints().stream().filter(c -> name.equalsIgnoreCase(c.getName())).findFirst()
						.orElse(null);
	}

	private static Index index(final Table table, final String name) {
		return table.getIndexes().stream().filter(i -> name.equalsIgnoreCase(i.getName())).findFirst().orElse(null);
	}

	private void overlayKeys(final TableSpec spec) {
		if (!spec.keys.isEmpty()) {
			overlayPrimaryKey(spec);
		}
		if (spec.mapping != null) {
			for (final DbUnique unique : spec.mapping.type().getAnnotationsByType(DbUnique.class)) {
				collect(() -> overlayUnique(spec, unique));
			}
			for (final DbIndex index : spec.mapping.type().getAnnotationsByType(DbIndex.class)) {
				collect(() -> overlayIndex(spec, index));
			}
			for (final DbCheck check : spec.mapping.type().getAnnotationsByType(DbCheck.class)) {
				collect(() -> overlayCheck(spec, check));
			}
		}
		if (spec.supplement != null) {
			for (final Constraint constraint : spec.supplement.getConstraints()) {
				if (!(constraint instanceof ForeignKeyConstraint)) {
					collect(() -> supplementConstraint(spec, constraint));
				}
			}
			for (final Index index : spec.supplement.getIndexes()) {
				collect(() -> supplementIndex(spec, index));
			}
		}
		if (spec.table.getPrimaryKeyConstraint() == null) {
			note(Code.NO_PRIMARY_KEY, name(spec.table),
					"The table has no primary key, so update, delete and merge" + " by object are not available");
		}
	}

	private static void overlayPrimaryKey(final TableSpec spec) {
		final Table table = spec.table;
		final List<String> wanted = spec.keys.stream().map(c -> c.name).toList();
		final DbTable annotation = spec.mapping.type().getAnnotation(DbTable.class);
		final String stated = annotation == null || annotation.primaryKeyName().isEmpty() ? null
				: annotation.primaryKeyName();
		final UniqueConstraint existing = table.getPrimaryKeyConstraint();
		if (existing != null && names(existing.getColumns()).equals(wanted)) {
			if (stated != null && !stated.equalsIgnoreCase(existing.getName())) {
				throw invalid("The primary key of " + name(table) + " is named " + existing.getName() + ", not "
						+ stated + "; use the existing name or rename it with a separate migration");
			}
			if (existing.getName() != null) {
				spec.constraintNames.add(existing.getName());
			}
			return;
		}
		final String name = stated != null ? stated
				: existing != null && existing.getName() != null ? existing.getName() : "PK_" + table.getName();
		if (existing != null) {
			table.getConstraints().remove(existing);
		}
		table.getConstraints().addPrimaryKeyConstraint(name, wanted.toArray(String[]::new));
		spec.constraintNames.add(name);
	}

	private static void overlayUnique(final TableSpec spec, final DbUnique unique) {
		final Table table = spec.table;
		final List<Column> columns = columns(spec, unique.properties(), "@DbUnique " + unique.name());
		requireNew(spec.constraintNames, unique.name(), table);
		final Constraint existing = constraint(table, unique.name());
		if (existing != null && !(existing instanceof final UniqueConstraint key && !key.isPrimaryKey())) {
			throw invalid("Constraint " + unique.name() + " of " + name(table) + " exists and is not a unique"
					+ " constraint");
		}
		if (existing instanceof final UniqueConstraint key && names(key.getColumns()).equals(columnNames(columns))) {
			spec.constraintNames.add(key.getName());
			return;
		}
		table.getConstraints().getUniqueConstraints().stream()
				.filter(c -> c != existing && !c.isPrimaryKey() && names(c.getColumns()).equals(columnNames(columns)))
				.findFirst().ifPresent(c -> {
					throw duplicate("unique constraint", c.getName(), unique.name(), table);
				});
		if (existing != null) {
			table.getConstraints().remove(existing);
		}
		table.getConstraints().addUniqueConstraint(unique.name(), columns.toArray(Column[]::new));
		spec.constraintNames.add(unique.name());
	}

	private static final java.util.regex.Pattern WHERE_KEYWORD = java.util.regex.Pattern.compile("(?i)^\\s*WHERE\\b");

	private void overlayIndex(final TableSpec spec, final DbIndex declared) {
		final Table table = spec.table;
		final String what = "@DbIndex " + declared.name() + " of " + spec.label;
		final List<Column> columns = columns(spec, declared.properties(), "@DbIndex " + declared.name());
		requireNew(spec.indexNames, declared.name(), table);
		final String where = declared.where();
		if (!where.isEmpty() && where.isBlank()) {
			throw invalid(what + " has a blank where; leave it empty to keep the baseline predicate");
		}
		if (WHERE_KEYWORD.matcher(where).find()) {
			throw invalid(what + " starts with the WHERE keyword; write only the predicate: " + where);
		}
		if (!where.isEmpty() && declared.noWhere()) {
			throw invalid(what + " states both where and noWhere; use one");
		}
		if (declared.includes().length > 0 && declared.noIncludes()) {
			throw invalid(what + " states both includes and noIncludes; use one");
		}
		final List<String> includes = declared.includes().length == 0 ? null
				: columnNames(columns(spec, declared.includes(), "@DbIndex " + declared.name() + " includes")).stream()
						.sorted().toList();
		final Index existing = index(table, declared.name());
		// The effective values: stated, cleared or kept from the baseline.
		String effectiveWhere = !where.isEmpty() ? where.strip()
				: declared.noWhere() || existing == null ? null : existing.getWhere();
		final List<String> effectiveIncludes = includes != null ? includes
				: declared.noIncludes() || existing == null ? List.of() : names(existing.getIncludedColumns());
		final List<String> keys = columnNames(columns);
		final List<String> overlap = effectiveIncludes.stream().filter(c -> contains(keys, c)).toList();
		if (!overlap.isEmpty()) {
			throw invalid(what + " has the key columns " + overlap + " also as included columns"
					+ (includes == null ? " of the baseline; state includes or noIncludes" : ""));
		}
		if (existing != null && !where.isEmpty() && existing.getWhere() != null && !existing.getWhere().isBlank()
				&& !existing.getWhere().equals(effectiveWhere)) {
			if (ExpressionTexts.sameText(existing.getWhere(), effectiveWhere)) {
				// Keep the baseline text: an equal predicate needs no DDL.
				effectiveWhere = existing.getWhere();
			} else if (!(provenance == BaselineProvenance.DECLARATION_CANDIDATE
					&& previouslyManagedIndex(table, existing))) {
				throw invalid(what + " differs from the baseline predicate: baseline " + existing.getWhere()
						+ ", declared " + effectiveWhere + ". sqlapp cannot tell a real change from the database"
						+ " rewriting the same expression, so no change SQL is generated. If both mean the same,"
						+ " declare the baseline text. To change the predicate, use the previous reviewed candidate"
						+ " as the baseline with its report as baselineReportFile, or change it in a separate"
						+ " reviewed migration");
			} else {
				note(Code.EXPRESSION_REPLACED, name(table) + "." + existing.getName(),
						"The index predicate changes from " + existing.getWhere() + " to " + effectiveWhere
								+ "; the SQL recreates the index");
			}
		}
		if (!where.isEmpty()) {
			note(Code.EXPRESSION_AS_WRITTEN, name(table) + "." + declared.name(),
					"The index predicate is SQL as written; nameCase, property mapping and column renames do not"
							+ " change it. It must use the final column names of the table: "
							+ String.join(", ", columns(table)));
		}
		final String finalWhere = effectiveWhere;
		if (existing != null && existing.isUnique() == declared.unique() && names(existing.getColumns()).equals(keys)
				&& java.util.Objects.equals(existing.getWhere(), finalWhere)
				&& sorted(names(existing.getIncludedColumns())).equals(sorted(effectiveIncludes))) {
			spec.indexNames.add(existing.getName());
			return;
		}
		table.getIndexes().stream()
				.filter(i -> i != existing && i.isUnique() == declared.unique() && names(i.getColumns()).equals(keys)
						&& java.util.Objects.equals(blankToNull(i.getWhere()), blankToNull(finalWhere))
						&& sorted(names(i.getIncludedColumns())).equals(sorted(effectiveIncludes)))
				.findFirst().ifPresent(i -> {
					throw duplicate("index", i.getName(), declared.name(), table);
				});
		// Start from the baseline index, so that unstated details such as its kind
		// stay.
		final Index index = existing == null ? new Index(declared.name()) : existing.clone();
		index.setName(declared.name());
		index.setUnique(declared.unique());
		if (existing == null || !names(existing.getColumns()).equals(keys)) {
			index.getColumns().clear();
			for (final Column column : columns) {
				index.getColumns().add(column);
			}
		}
		index.setWhere(finalWhere);
		if (existing == null || !sorted(names(existing.getIncludedColumns())).equals(sorted(effectiveIncludes))
				|| includes != null) {
			index.getIncludedColumns().clear();
			index.getIncludedColumns().add(effectiveIncludes.toArray(String[]::new));
		}
		if (existing != null) {
			table.getIndexes().remove(existing);
		}
		table.getIndexes().add(index);
		spec.indexNames.add(declared.name());
		checkIndexSql(table, index, what);
	}

	/**
	 * Fails when the database cannot create the predicate or the included columns.
	 */
	private void checkIndexSql(final Table table, final Index index, final String what) {
		if ((index.getWhere() == null || index.getWhere().isBlank()) && index.getIncludedColumns().isEmpty()) {
			return;
		}
		final Dialect dialect = dialect();
		if (dialect == null) {
			return;
		}
		try {
			dialect.createSqlFactoryRegistry().createSql(index, dev.sqlapp.data.db.sql.SqlType.CREATE);
		} catch (final IllegalArgumentException | UnsupportedOperationException e) {
			throw invalid(what + " cannot be created on " + dialect.getProductName() + ": " + e.getMessage());
		}
	}

	/**
	 * Whether the previous scope manages the index, so that its predicate was
	 * declared.
	 */
	private boolean previouslyManagedIndex(final Table table, final Index index) {
		return previous.find(table).map(managed -> contains(managed.indexes(), index.getName())).orElse(false);
	}

	private static List<String> sorted(final List<String> names) {
		return names.stream().sorted().toList();
	}

	private static String blankToNull(final String text) {
		return text == null || text.isBlank() ? null : text;
	}

	/** Matches a CHECK keyword written at the start of a declared expression. */
	private static final java.util.regex.Pattern CHECK_KEYWORD = java.util.regex.Pattern.compile("(?i)^\\s*CHECK\\b");

	private void overlayCheck(final TableSpec spec, final DbCheck declared) {
		final Table table = spec.table;
		final String what = "@DbCheck " + declared.name() + " of " + spec.label;
		requireNew(spec.constraintNames, declared.name(), table);
		final String expression = declared.expression();
		if (expression.isBlank()) {
			throw invalid(what + " has an empty expression");
		}
		if (CHECK_KEYWORD.matcher(expression).find()) {
			throw invalid(what + " starts with the CHECK keyword; write only the condition: " + expression);
		}
		final Constraint existing = constraint(table, declared.name());
		if (existing != null && !(existing instanceof CheckConstraint)) {
			throw invalid("Constraint " + existing.getName() + " of " + name(table)
					+ " exists and is not a CHECK constraint");
		}
		note(Code.EXPRESSION_AS_WRITTEN, name(table) + "." + declared.name(),
				"The CHECK expression is SQL as written; nameCase, property mapping and column renames do not"
						+ " change it. It must use the final column names of the table: "
						+ String.join(", ", columns(table)));
		if (existing instanceof final CheckConstraint check) {
			final String current = check.getExpression();
			if (current == null) {
				throw invalid("CHECK constraint " + check.getName() + " of " + name(table)
						+ " has no expression in the baseline, so " + what + " cannot be compared with it; record the"
						+ " expression in the baseline or change the constraint in a separate reviewed migration");
			}
			if (current.equals(expression) || ExpressionTexts.sameText(current, expression)) {
				// Keep the baseline text: an equal condition needs no DDL.
				spec.constraintNames.add(check.getName());
				return;
			}
			if (!(provenance == BaselineProvenance.DECLARATION_CANDIDATE && previouslyManaged(table, check))) {
				throw invalid(what + " differs from the baseline: baseline " + current + ", declared " + expression
						+ ". sqlapp cannot tell a real change from the database rewriting the same expression, so no"
						+ " change SQL is generated. If both mean the same, declare the baseline text. To change the"
						+ " condition, use the previous reviewed candidate as the baseline with its report as"
						+ " baselineReportFile, declare it under a new name and drop the old constraint, or change it"
						+ " in a separate reviewed migration");
			}
			note(Code.EXPRESSION_REPLACED, name(table) + "." + check.getName(),
					"The CHECK expression changes from " + current + " to " + expression
							+ "; the SQL replaces the constraint, which checks every existing row");
			table.getConstraints().remove(existing);
		}
		table.getConstraints().addCheckConstraint(declared.name(), expression);
		spec.constraintNames.add(declared.name());
	}

	/**
	 * Whether the previous scope manages the constraint, so that its baseline text
	 * was declared rather than exported.
	 */
	private boolean previouslyManaged(final Table table, final Constraint constraint) {
		return previous.find(table).map(managed -> contains(managed.constraints(), constraint.getName())).orElse(false);
	}

	private static List<String> columns(final Table table) {
		return table.getColumns().stream().map(Column::getName).toList();
	}

	/**
	 * Column renames never rewrite the text of CHECK conditions and index
	 * predicates, so each table with both needs a manual review.
	 */
	private void noteExpressionsOnRenamedTables() {
		for (final TableSpec spec : specs) {
			final List<ColumnRenameDeclaration> renames = declaration.renames.forTable(spec.table);
			if (renames.isEmpty()) {
				continue;
			}
			final List<String> objects = new ArrayList<>();
			spec.table.getConstraints().getCheckConstraints().stream()
					.filter(c -> c.getExpression() != null && !c.getExpression().isBlank())
					.forEach(c -> objects.add("CHECK " + c.getName()));
			spec.table.getIndexes().stream().filter(i -> i.getWhere() != null && !i.getWhere().isBlank())
					.forEach(i -> objects.add("INDEX " + i.getName()));
			if (!objects.isEmpty()) {
				note(Code.EXPRESSION_ON_RENAMED_TABLE, name(spec.table),
						"Column renames " + renames.stream().map(r -> r.from() + " -> " + r.to()).toList()
								+ " do not rewrite the SQL text of " + objects
								+ "; review that each expression uses the final column names");
			}
		}
	}

	private static MappingException duplicate(final String kind, final String existing, final String declared,
			final Table table) {
		return invalid("Table " + name(table) + " already has the " + kind + " " + existing + " on the columns of "
				+ declared + "; declare the existing name instead");
	}

	private static void requireNew(final Set<String> names, final String name, final Table table) {
		if (name.isBlank()) {
			throw invalid("A constraint or index annotation for table " + name(table) + " has an empty name");
		}
		if (contains(names, name)) {
			throw invalid("The name " + name + " is declared more than once for table " + name(table));
		}
	}

	private static void supplementConstraint(final TableSpec spec, final Constraint supplement) {
		final Table table = spec.table;
		final boolean primary = supplement instanceof final UniqueConstraint key && key.isPrimaryKey();
		if (supplement.getName() == null && !primary) {
			throw invalid("A supplemental constraint of " + name(table) + " has no name");
		}
		final Constraint existing = primary ? table.getPrimaryKeyConstraint() : constraint(table, supplement.getName());
		final Constraint copy = supplement.clone();
		if (existing != null) {
			final boolean same = existing instanceof final UniqueConstraint a
					&& copy instanceof final UniqueConstraint b
							? a.isPrimaryKey() == b.isPrimaryKey()
									&& names(a.getColumns()).equals(names(b.getColumns()))
							: existing.equals(copy);
			if (same) {
				if (existing.getName() != null) {
					spec.constraintNames.add(existing.getName());
				}
				return;
			}
			if (primary ? !spec.keys.isEmpty() : contains(spec.constraintNames, supplement.getName())) {
				throw invalid("Conflict on constraint " + existing.getName() + " of " + name(table)
						+ ": Java and the supplement declare it differently");
			}
			table.getConstraints().remove(existing);
		}
		if (copy instanceof final UniqueConstraint key) {
			names(key.getColumns()).forEach(n -> require(table, n, "Supplemental constraint " + copy.getName()));
		}
		table.getConstraints().add(copy);
		if (copy.getName() != null) {
			spec.constraintNames.add(copy.getName());
		}
	}

	private static void supplementIndex(final TableSpec spec, final Index supplement) {
		final Table table = spec.table;
		if (supplement.getName() == null) {
			throw invalid("A supplemental index of " + name(table) + " has no name");
		}
		final Index existing = index(table, supplement.getName());
		final Index copy = supplement.clone();
		if (existing != null) {
			if (existing.equals(copy)) {
				spec.indexNames.add(existing.getName());
				return;
			}
			if (contains(spec.indexNames, supplement.getName())) {
				throw invalid("Conflict on index " + existing.getName() + " of " + name(table)
						+ ": Java and the supplement declare it differently");
			}
			table.getIndexes().remove(existing);
		}
		table.getIndexes().add(copy);
		spec.indexNames.add(copy.getName());
	}

	private void overlayForeignKeys(final TableSpec spec) {
		if (spec.mapping != null) {
			for (final DbForeignKey key : spec.mapping.type().getAnnotationsByType(DbForeignKey.class)) {
				collect(() -> overlayForeignKey(spec, key));
			}
		}
		if (spec.supplement != null) {
			for (final ForeignKeyConstraint key : spec.supplement.getConstraints().getForeignKeyConstraints()) {
				collect(() -> supplementForeignKey(spec, key));
			}
		}
	}

	private void overlayForeignKey(final TableSpec spec, final DbForeignKey declared) {
		final String what = "@DbForeignKey " + declared.name();
		if (declared.virtual() && (declared.onDelete() != CascadeRule.None || declared.onUpdate() != CascadeRule.None)) {
			throw invalid(what + " is virtual: onDelete and onUpdate require a physical foreign key");
		}
		final TableSpec target = byType.get(declared.references());
		if (target == null) {
			throw invalid(what + " of " + spec.label + " references " + declared.references().getName()
					+ ", which is not declared");
		}
		final List<Column> columns = columns(spec, declared.properties(), what);
		final List<Column> related;
		if (declared.referencedProperties().length > 0) {
			related = columns(target, declared.referencedProperties(), what + " (referenced side)");
		} else {
			final UniqueConstraint key = target.table.getPrimaryKeyConstraint();
			if (key == null) {
				throw invalid(what + " of " + spec.label + " needs referencedProperties: " + name(target.table)
						+ " has no primary key");
			}
			related = names(key.getColumns()).stream().map(n -> target.table.getColumns().get(n)).toList();
		}
		if (columns.size() != related.size()) {
			throw invalid(what + " of " + spec.label + " has " + columns.size() + " columns but references "
					+ related.size() + " columns of " + name(target.table));
		}
		final Set<String> relatedNames = Set.copyOf(columnNames(related));
		if (target.table.getConstraints().getUniqueConstraints().stream()
				.noneMatch(u -> Set.copyOf(names(u.getColumns())).equals(relatedNames))) {
			throw invalid(what + " of " + spec.label + " references " + columnNames(related) + ", which is neither the"
					+ " primary key nor a unique constraint of " + name(target.table));
		}
		for (int i = 0; i < columns.size(); i++) {
			if (columns.get(i).getDataType() != related.get(i).getDataType()) {
				throw invalid(what + " of " + spec.label + " links " + columns.get(i).getName() + " ("
						+ columns.get(i).getDataType() + ") to " + name(target.table) + "." + related.get(i).getName()
						+ " (" + related.get(i).getDataType() + ")");
			}
		}
		final ForeignKeyConstraint key = new ForeignKeyConstraint(declared.name(), columns.toArray(Column[]::new),
				related.toArray(Column[]::new));
		key.setVirtual(declared.virtual());
		key.setDeleteRule(rule(declared.onDelete()));
		key.setUpdateRule(rule(declared.onUpdate()));
		requireNew(spec.constraintNames, key.getName(), spec.table);
		putForeignKey(spec, key, false);
	}

	private void supplementForeignKey(final TableSpec spec, final ForeignKeyConstraint supplement) {
		final String what = "Supplemental foreign key " + supplement.getName() + " of " + name(spec.table);
		if (supplement.getName() == null) {
			throw invalid("A supplemental foreign key of " + name(spec.table) + " has no name");
		}
		final String schema = supplement.getRelatedTableSchemaName() != null ? supplement.getRelatedTableSchemaName()
				: spec.table.getSchemaName();
		final Table target = EntityBinding.findTable(tables(), supplement.getRelatedTableName(), schema, null, what);
		if (target == null) {
			throw invalid(what + " references unknown table " + supplement.getRelatedTableName());
		}
		final List<Column> columns = supplement.getColumns().stream().map(c -> require(spec.table, c.getName(), what))
				.toList();
		final List<Column> related = names(supplement.getRelatedColumns()).stream().map(n -> require(target, n, what))
				.toList();
		final ForeignKeyConstraint copy = (ForeignKeyConstraint) supplement.clone();
		copy.setColumns(columns);
		copy.setRelatedColumns(related.toArray(Column[]::new));
		putForeignKey(spec, copy, contains(spec.constraintNames, supplement.getName()));
	}

	private static Column require(final Table table, final String name, final String what) {
		final Column column = EntityBinding.findColumn(table, name, what);
		if (column == null) {
			throw invalid(what + " names unknown column " + name + " of " + name(table));
		}
		return column;
	}

	private static void putForeignKey(final TableSpec spec, final ForeignKeyConstraint key, final boolean declared) {
		final Table table = spec.table;
		final Constraint existing = constraint(table, key.getName());
		if (existing instanceof final ForeignKeyConstraint current && sameForeignKey(current, key)) {
			spec.constraintNames.add(current.getName());
			return;
		}
		if (existing != null) {
			if (declared || !(existing instanceof ForeignKeyConstraint)) {
				throw invalid("Conflict on constraint " + key.getName() + " of " + name(table)
						+ (declared ? ": Java and the supplement declare it differently"
								: ": the existing constraint is not a foreign key"));
			}
			table.getConstraints().remove(existing);
		} else {
			table.getConstraints().getForeignKeyConstraints().stream().filter(f -> sameForeignKey(f, key)).findFirst()
					.ifPresent(f -> {
						throw duplicate("foreign key", f.getName(), key.getName(), table);
					});
		}
		table.getConstraints().add(key);
		spec.constraintNames.add(key.getName());
	}

	private static boolean sameForeignKey(final ForeignKeyConstraint a, final ForeignKeyConstraint b) {
		return a.isVirtual() == b.isVirtual()
				&& columnNames(a.getColumns()).equals(columnNames(b.getColumns()))
				&& SchemaUtils.isSameTable(a.getRelatedTable(), b.getRelatedTable())
				&& names(a.getRelatedColumns()).equals(names(b.getRelatedColumns()))
				&& rule(a.getDeleteRule()) == rule(b.getDeleteRule())
				&& rule(a.getUpdateRule()) == rule(b.getUpdateRule());
	}

	private void ensureVirtualForeignKeyIndexes(final TableSpec spec) {
		final Table table = spec.table;
		for (final ForeignKeyConstraint key : table.getConstraints().getForeignKeyConstraints()) {
			if (!key.isVirtual()) {
				continue;
			}
			final List<String> columns = columnNames(key.getColumns());
			final Index existing = table.getIndexes().stream()
					.filter(i -> !i.isVirtual() && blankToNull(i.getWhere()) == null
							&& !explicitlyDropped(table, SchemaDrop.Kind.INDEX, i.getName())
							&& (i.getIndexType() == null || i.getIndexType() == IndexType.BTree)
							&& startsWith(names(i.getColumns()), columns)).findFirst().orElse(null);
			if (existing != null) {
				// Keep generated indexes managed on subsequent runs, including completeScope.
				if (previouslyManagedIndex(table, existing)) {
					spec.indexNames.add(existing.getName());
				}
				continue;
			}
			if (table.getConstraints().getUniqueConstraints().stream()
					.anyMatch(u -> !u.isVirtual() && !explicitlyDropped(table, SchemaDrop.Kind.CONSTRAINT, u.getName())
							&& startsWith(names(u.getColumns()), columns))) {
				continue;
			}
			final String base = "ix_" + key.getName();
			String indexName = base;
			for (int suffix = 2; indexNameUnavailable(table, indexName); suffix++) {
				indexName = base + "_" + suffix;
			}
			final Index index = new Index(indexName);
			columns.forEach(n -> index.getColumns().add(table.getColumns().get(n)));
			table.getIndexes().add(index);
			spec.indexNames.add(indexName);
			note(Code.VIRTUAL_FOREIGN_KEY_INDEX_CREATED, name(table) + "." + key.getName(),
					"No supporting index for virtual foreign key " + columns + "; generated " + indexName);
		}
	}

	private boolean explicitlyDropped(final Table table, final SchemaDrop.Kind kind, final String name) {
		return declaration.drops.stream().anyMatch(d -> d.kind() == kind && d.table().equalsIgnoreCase(table.getName())
				&& d.name().equalsIgnoreCase(name)
				&& (d.schema() == null || d.schema().equalsIgnoreCase(table.getSchemaName()))
				&& (d.catalog() == null || d.catalog().equalsIgnoreCase(table.getCatalogName())));
	}

	private boolean indexNameUnavailable(final Table table, final String name) {
		return explicitlyDropped(table, SchemaDrop.Kind.INDEX, name)
				|| table.getSchema().getTables().stream().anyMatch(t -> index(t, name) != null || constraint(t, name) != null);
	}

	private static boolean startsWith(final List<String> indexed, final List<String> columns) {
		return indexed.size() >= columns.size() && indexed.subList(0, columns.size()).equals(columns);
	}

	/** NO ACTION is the absence of a rule. */
	private static CascadeRule rule(final CascadeRule rule) {
		return rule == CascadeRule.None ? null : rule;
	}

	// ---- drops and scope
	// ----------------------------------------------------------------

	private TableSpec spec(final Table table) {
		return specs.stream().filter(s -> s.table == table).findFirst().orElse(null);
	}

	private static boolean contains(final Iterable<String> names, final String name) {
		for (final String value : names) {
			if (value != null && value.equalsIgnoreCase(name)) {
				return true;
			}
		}
		return false;
	}

	private boolean isDeclared(final Table table, final SchemaDrop.Kind kind, final String name) {
		final TableSpec spec = spec(table);
		return spec != null && switch (kind) {
		case TABLE -> true;
		case COLUMN -> contains(spec.columnNames(), name);
		case CONSTRAINT -> contains(spec.constraintNames, name);
		case INDEX -> contains(spec.indexNames, name);
		case SEQUENCE -> false;
		};
	}

	private void applyDrops() {
		final List<SchemaDrop> drops = new ArrayList<>(declaration.drops);
		drops.removeIf(d -> d.kind() == SchemaDrop.Kind.SEQUENCE);
		if (declaration.completeScope) {
			drops.addAll(undeclared());
		}
		// A table drop covers the foreign keys between dropped tables.
		final List<Table> tables = new ArrayList<>();
		for (final SchemaDrop drop : drops) {
			if (drop.kind() == SchemaDrop.Kind.TABLE) {
				collect(() -> {
					final Table table = dropTarget(drop);
					if (table != null) {
						tables.add(table);
					}
				});
			}
		}
		// Foreign keys first, so that a key and its references can go together.
		drops.stream().filter(d -> d.kind() != SchemaDrop.Kind.TABLE).sorted(Comparator.comparing(this::dropOrder))
				.forEach(drop -> collect(() -> {
					final Table table = dropTarget(drop);
					if (table != null) {
						dropObject(table, drop, tables);
					}
				}));
		for (final Table table : tables) {
			final List<String> references = references(table, null, tables);
			if (!references.isEmpty()) {
				errors.add("Cannot drop table " + name(table) + ": foreign keys reference it: " + references
						+ "; drop those too");
			}
		}
		for (final Table table : tables) {
			final String name = name(table);
			schemas().forEach(schema -> schema.getTables().removeIf(t -> t == table));
			note(Code.DROPPED, "drop table " + name, "Removed from the candidate");
		}
		applySequenceDrops();
	}

	private int dropOrder(final SchemaDrop drop) {
		if (drop.kind() == SchemaDrop.Kind.COLUMN) {
			return 2;
		}
		return tables().stream().filter(t -> t.getName().equalsIgnoreCase(drop.table()))
				.anyMatch(t -> constraint(t, drop.name()) instanceof ForeignKeyConstraint) ? 0 : 1;
	}

	/** Managed objects that exist but are not declared any more. */
	private List<SchemaDrop> undeclared() {
		final List<SchemaDrop> drops = new ArrayList<>();
		for (final ManagedTable managed : previous.tables()) {
			final Table table = managedTable(managed);
			if (table == null) {
				continue;
			}
			final Function<SchemaDrop.Kind, Function<String, SchemaDrop>> of = kind -> name -> new SchemaDrop(
					managed.catalog(), managed.schema(), managed.name(), kind, name);
			if (spec(table) == null) {
				drops.add(of.apply(SchemaDrop.Kind.TABLE).apply(null));
				continue;
			}
			managed.indexes().stream()
					.filter(n -> index(table, n) != null && !isDeclared(table, SchemaDrop.Kind.INDEX, n))
					.map(of.apply(SchemaDrop.Kind.INDEX)).forEach(drops::add);
			managed.constraints().stream()
					.filter(n -> constraint(table, n) != null && !isDeclared(table, SchemaDrop.Kind.CONSTRAINT, n))
					.map(of.apply(SchemaDrop.Kind.CONSTRAINT)).forEach(drops::add);
			managed.columns().stream()
					.filter(n -> table.getColumns().get(n) != null && !isDeclared(table, SchemaDrop.Kind.COLUMN, n))
					.map(of.apply(SchemaDrop.Kind.COLUMN)).forEach(drops::add);
		}
		// An object named by an explicit drop is not dropped twice.
		drops.removeIf(d -> declaration.drops.stream()
				.anyMatch(e -> e.kind() == d.kind() && e.table().equalsIgnoreCase(d.table())
						&& (e.schema() == null || e.schema().equalsIgnoreCase(d.schema()))
						&& (d.name() == null || d.name().equalsIgnoreCase(e.name()))));
		return drops;
	}

	private Table managedTable(final ManagedTable managed) {
		return tables().stream().filter(managed::isFor).findFirst().orElse(null);
	}

	private Table dropTarget(final SchemaDrop drop) {
		final Table table = EntityBinding.findTable(tables(), drop.table(), drop.schema(), drop.catalog(),
				drop.toString());
		if (table == null) {
			note(Code.DROP_ALREADY_APPLIED, drop.toString(), "The table is not in the baseline; remove the drop");
			return null;
		}
		if (spec(table) == null && previous.find(table).isEmpty()) {
			throw invalid("Cannot " + drop + ": the table is not managed by the Java declarations; drop it with a"
					+ " versioned migration");
		}
		if (isDeclared(table, drop.kind(), drop.name())) {
			throw invalid("Cannot " + drop + ": it is still declared");
		}
		return table;
	}

	private void dropObject(final Table table, final SchemaDrop drop, final List<Table> droppedTables) {
		final boolean dropped = switch (drop.kind()) {
		case COLUMN -> {
			final Column column = EntityBinding.findColumn(table, drop.name(), drop.toString());
			if (column != null) {
				final List<String> users = users(table, column.getName(), droppedTables);
				if (!users.isEmpty()) {
					throw invalid("Cannot " + drop + ": the column is used by " + users + "; drop those too");
				}
				table.getColumns().remove(column);
			}
			yield column != null;
		}
		case CONSTRAINT -> {
			final Constraint constraint = constraint(table, drop.name());
			if (constraint != null) {
				if (constraint instanceof final UniqueConstraint key) {
					requireUnreferenced(table, key, drop, droppedTables);
				}
				table.getConstraints().remove(constraint);
			}
			yield constraint != null;
		}
		default -> {
			final Index index = index(table, drop.name());
			if (index != null) {
				table.getIndexes().remove(index);
			}
			yield index != null;
		}
		};
		if (dropped) {
			note(Code.DROPPED, drop.toString(), "Removed from the candidate");
		} else {
			note(Code.DROP_ALREADY_APPLIED, drop.toString(), "The object is not in the baseline; remove the drop");
		}
	}

	/** Constraints and indexes using the column, including foreign keys to it. */
	private List<String> users(final Table table, final String column, final List<Table> droppedTables) {
		final Set<String> users = new LinkedHashSet<>();
		table.getConstraints().getUniqueConstraints().stream().filter(k -> contains(names(k.getColumns()), column))
				.forEach(k -> users.add(k.getName() != null ? k.getName()
						: k.isPrimaryKey() ? "the primary key" : "an unnamed unique constraint"));
		table.getConstraints().getForeignKeyConstraints().stream()
				.filter(k -> contains(columnNames(k.getColumns()), column))
				.forEach(k -> users.add(k.getName() != null ? k.getName() : "an unnamed foreign key"));
		table.getIndexes().stream().filter(i -> contains(names(i.getColumns()), column))
				.forEach(i -> users.add(i.getName() != null ? i.getName() : "an unnamed index"));
		users.addAll(references(table, List.of(column), droppedTables));
		return List.copyOf(users);
	}

	private void requireUnreferenced(final Table table, final UniqueConstraint key, final SchemaDrop drop,
			final List<Table> droppedTables) {
		final Set<String> columns = Set.copyOf(names(key.getColumns()));
		final List<String> references = foreignKeysTo(table, droppedTables)
				.filter(f -> Set.copyOf(names(f.getRelatedColumns())).equals(columns)).map(Constraint::getName)
				.toList();
		if (!references.isEmpty()) {
			throw invalid("Cannot " + drop + ": foreign keys reference it: " + references);
		}
	}

	private java.util.stream.Stream<ForeignKeyConstraint> foreignKeysTo(final Table table,
			final List<Table> droppedTables) {
		return tables().stream().filter(t -> !containsSame(droppedTables, t))
				.flatMap(t -> t.getConstraints().getForeignKeyConstraints().stream())
				.filter(f -> SchemaUtils.isSameTable(f.getRelatedTable(), table));
	}

	private static boolean containsSame(final List<Table> tables, final Table table) {
		return tables.stream().anyMatch(t -> t == table);
	}

	/** Remaining foreign keys to the table, or to any of its named columns. */
	private List<String> references(final Table table, final List<String> columns, final List<Table> droppedTables) {
		return foreignKeysTo(table, droppedTables).filter(
				f -> columns == null || names(f.getRelatedColumns()).stream().anyMatch(n -> contains(columns, n)))
				.map(f -> f.getTableName() + "." + f.getName()).toList();
	}

	// ---- sequences
	// ---------------------------------------------------------------------

	private static final class SequenceSpec {
		String label;
		DbSequence declared;
		Sequence sequence;
	}

	private static String key(final Sequence sequence) {
		return lower(sequence.getCatalogName()) + "." + lower(sequence.getSchemaName()) + "."
				+ lower(sequence.getName());
	}

	/** Without the catalog, which a declaration may name for the first time. */
	private static String baselineKey(final Sequence sequence) {
		return lower(sequence.getSchemaName()) + "." + lower(sequence.getName());
	}

	private static String lower(final String value) {
		return value == null ? "" : value.toLowerCase(Locale.ROOT);
	}

	private static String name(final Sequence sequence) {
		return (sequence.getCatalogName() == null ? "" : sequence.getCatalogName() + ".")
				+ (sequence.getSchemaName() == null ? "" : sequence.getSchemaName() + ".") + sequence.getName();
	}

	private static boolean sameValues(final DbSequence a, final DbSequence b) {
		return a.startSpecified() == b.startSpecified() && a.start() == b.start()
				&& a.incrementSpecified() == b.incrementSpecified() && a.increment() == b.increment();
	}

	private void declareSequence(final TableSpec spec, final DbSequence declared) {
		if (declared.name().isBlank()) {
			throw invalid(spec.label + " has a @DbSequence without a name");
		}
		final String label = spec.label + " @DbSequence(" + declared.name() + ")";
		if (!declared.startSpecified() && declared.start() != 0) {
			throw invalid(label + " states start " + declared.start() + " without startSpecified = true");
		}
		if (!declared.incrementSpecified() && declared.increment() != 0) {
			throw invalid(label + " states increment " + declared.increment() + " without incrementSpecified = true");
		}
		if (declared.incrementSpecified() && declared.increment() == 0) {
			throw invalid(label + " has increment 0");
		}
		final Dialect dialect = dialect();
		// The generated SQL, not supportsSequence(): several dialects with sequences do
		// not override that flag.
		if (dialect != null && dialect.createSqlFactoryRegistry()
				.createSql(new Sequence(declared.name()), dev.sqlapp.data.db.sql.SqlType.CREATE).isEmpty()) {
			throw invalid(label + ": sqlapp cannot create sequences for " + dialect);
		}
		final Schema schema = declared.schema().isEmpty() && declared.catalog().isEmpty() ? schemaOf(spec.table)
				: targetSchema(declared.schema().isEmpty() ? spec.table.getSchemaName() : declared.schema(),
						declared.catalog().isEmpty() ? spec.table.getCatalogName() : declared.catalog(), label);
		Sequence sequence = findSequence(schema, declared.name(), label);
		final boolean created = sequence == null;
		if (created) {
			sequence = new Sequence(declared.name());
			schema.getSequences().add(sequence);
		}
		final SequenceSpec other = sequences.get(key(sequence));
		if (other != null) {
			if (!sameValues(other.declared, declared)) {
				throw invalid(label + " and " + other.label + " state different values for sequence " + name(sequence));
			}
			return;
		}
		final boolean inBaseline = baselineSequences.contains(baselineKey(sequence));
		final boolean supplemented = !created && isSupplemented(sequence);
		if (declared.incrementSpecified()) {
			final BigInteger value = BigInteger.valueOf(declared.increment());
			final BigInteger current = sequence.getIncrementBy();
			if (supplemented && current != null && current.compareTo(value) != 0) {
				throw invalid(label + " states increment " + value + " but the supplemental Schema states " + current);
			}
			sequence.setIncrementBy(value);
		}
		if (declared.startSpecified()) {
			final BigInteger value = BigInteger.valueOf(declared.start());
			final BigInteger current = sequence.getStartValue();
			if (supplemented && current != null && current.compareTo(value) != 0) {
				throw invalid(label + " states start " + value + " but the supplemental Schema states " + current);
			}
			if (!inBaseline) {
				sequence.setStartValue(value);
			} else if (current == null || current.compareTo(value) != 0) {
				note(Code.SEQUENCE_START_KEPT, name(sequence),
						"The sequence exists, so its start " + (current == null ? "(not in the baseline)" : current)
								+ " is kept instead of " + value
								+ "; restart a live sequence with a reviewed migration");
			}
		}
		if (created) {
			final List<String> unstated = new ArrayList<>();
			if (!declared.startSpecified()) {
				unstated.add("start");
			}
			if (!declared.incrementSpecified()) {
				unstated.add("increment");
			}
			if (!unstated.isEmpty()) {
				note(Code.SEQUENCE_DATABASE_DEFAULTS, name(sequence),
						"The " + String.join(" and ", unstated) + " of the new sequence follow the database default");
			}
		}
		final SequenceSpec added = new SequenceSpec();
		added.label = label;
		added.declared = declared;
		added.sequence = sequence;
		sequences.put(key(sequence), added);
	}

	/**
	 * Resolves {@link DbGenerated#sequence()} once the declared sequences exist,
	 * and checks that the target can generate values from it.
	 */
	private void associateSequence(final TableSpec spec, final ColumnSpec declared) {
		final String label = name(spec.table) + "." + declared.name + " (" + spec.label + "." + declared.property + ")";
		final Column column = spec.table.getColumns().get(declared.name);
		if (column.isIdentity()) {
			throw invalid(label + " is an identity column and names sequence " + declared.sequence + "; use one");
		}
		final String schemaName = declared.values.getSequenceSchemaName();
		final String name = declared.values.getSequenceName();
		List<Sequence> found;
		if (schemaName != null) {
			found = allSequences().stream().filter(s -> schemaName.equalsIgnoreCase(s.getSchemaName())).toList();
		} else {
			found = schemaOf(spec.table).getSequences().stream().toList();
			if (found.stream().noneMatch(s -> name.equalsIgnoreCase(s.getName()))) {
				found = allSequences();
			}
		}
		found = found.stream().filter(s -> name.equalsIgnoreCase(s.getName())).toList();
		if (found.size() > 1 && found.stream().filter(s -> name.equals(s.getName())).count() == 1) {
			found = found.stream().filter(s -> name.equals(s.getName())).toList();
		}
		if (found.isEmpty()) {
			throw invalid(label + " names sequence " + declared.sequence
					+ ", which is not declared with @DbSequence and not in the baseline or a supplement");
		}
		if (found.size() > 1) {
			throw invalid(label + " names sequence " + declared.sequence + ", which is ambiguous: "
					+ found.stream().map(SchemaDeclarationCompiler::name).toList() + "; use SCHEMA.NAME");
		}
		final Sequence sequence = found.get(0);
		column.setSequenceName(sequence.getName());
		column.setSequenceSchemaName(
				Objects.equals(sequence.getSchemaName(), spec.table.getSchemaName()) ? null : sequence.getSchemaName());
		final Dialect dialect = dialect();
		if (dialect != null && !dialect.supportsSequencePreallocation()
				&& !createSqlUses(dialect, spec.table, sequence)) {
			throw invalid(label + ": sqlapp cannot take values from sequence " + name(sequence)
					+ " before an INSERT on " + dialect
					+ ", and its CREATE TABLE does not use the sequence; state a defaultValue that uses it");
		}
	}

	/** Whether the dialect's CREATE TABLE for the table names the sequence. */
	private static boolean createSqlUses(final Dialect dialect, final Table table, final Sequence sequence) {
		final Pattern word = Pattern.compile("(?i)(?<![\\w$])" + Pattern.quote(sequence.getName()) + "(?![\\w$])");
		try {
			return dialect.createSqlFactoryRegistry().createSql(table, dev.sqlapp.data.db.sql.SqlType.CREATE).stream()
					.anyMatch(operation -> word.matcher(operation.getSqlText()).find());
		} catch (final RuntimeException e) {
			// The SQL is generated and reported later; do not hide that error here.
			return true;
		}
	}

	private Schema schemaOf(final Table table) {
		return schemas().stream().filter(s -> s.getTables().stream().anyMatch(t -> t == table)).findFirst()
				.orElseThrow();
	}

	private static Sequence findSequence(final Schema schema, final String name, final String label) {
		final Sequence exact = schema.getSequences().get(name);
		if (exact != null) {
			return exact;
		}
		final List<Sequence> found = schema.getSequences().stream().filter(s -> name.equalsIgnoreCase(s.getName()))
				.toList();
		if (found.size() > 1) {
			throw invalid(label + " names sequence " + name + ", which is ambiguous: "
					+ found.stream().map(Sequence::getName).toList());
		}
		return found.isEmpty() ? null : found.get(0);
	}

	private boolean isSupplemented(final Sequence sequence) {
		return supplementSchemas().stream()
				.filter(s -> s.getName() == null || s.getName().equalsIgnoreCase(sequence.getSchemaName()))
				.flatMap(s -> s.getSequences().stream())
				.anyMatch(s -> s.getName().equalsIgnoreCase(sequence.getName()));
	}

	private List<Sequence> allSequences() {
		return schemas().stream().flatMap(s -> s.getSequences().stream()).toList();
	}

	private Sequence managedSequence(final ManagedSequence managed) {
		return allSequences().stream().filter(managed::isFor).findFirst().orElse(null);
	}

	private static boolean matches(final SchemaDrop drop, final Sequence sequence) {
		return (drop.catalog() == null || drop.catalog().equalsIgnoreCase(sequence.getCatalogName()))
				&& (drop.schema() == null || drop.schema().equalsIgnoreCase(sequence.getSchemaName()))
				&& drop.name().equalsIgnoreCase(sequence.getName());
	}

	/**
	 * Explicit sequence drops, and with completeScope the managed sequences no Bean
	 * declares.
	 */
	private void applySequenceDrops() {
		final List<SchemaDrop> drops = new ArrayList<>(
				declaration.drops.stream().filter(d -> d.kind() == SchemaDrop.Kind.SEQUENCE).toList());
		if (declaration.completeScope) {
			for (final ManagedSequence managed : previous.sequences()) {
				final Sequence sequence = managedSequence(managed);
				if (sequence != null && !sequences.containsKey(key(sequence))
						&& drops.stream().noneMatch(d -> matches(d, sequence))) {
					drops.add(new SchemaDrop(managed.catalog(), managed.schema(), null, SchemaDrop.Kind.SEQUENCE,
							managed.name()));
				}
			}
		}
		for (final SchemaDrop drop : drops) {
			collect(() -> dropSequence(drop));
		}
	}

	private void dropSequence(final SchemaDrop drop) {
		final List<Sequence> found = allSequences().stream().filter(s -> matches(drop, s)).toList();
		if (found.isEmpty()) {
			note(Code.DROP_ALREADY_APPLIED, drop.toString(), "The sequence is not in the baseline; remove the drop");
			return;
		}
		if (found.size() > 1) {
			throw invalid("Cannot " + drop + ": the name is ambiguous: " + found.stream().map(s -> name(s)).toList()
					+ "; name the schema");
		}
		final Sequence sequence = found.get(0);
		final SequenceSpec declared = sequences.get(key(sequence));
		if (declared != null) {
			throw invalid("Cannot " + drop + ": " + declared.label + " still declares it");
		}
		if (!previous.manages(sequence)) {
			throw invalid("Cannot " + drop + ": the sequence is not managed by the Java declarations; drop it with a"
					+ " versioned migration");
		}
		final List<String> users = sequenceUsers(schemas(), sequence);
		if (!users.isEmpty()) {
			throw invalid("Cannot " + drop + ": it is still used by " + users + "; stop using it first");
		}
		// Dialects order a schema diff differently, and some emit every DROP first.
		final List<String> previousUsers = sequenceUsers(baselineSchemas(), sequence);
		if (!previousUsers.isEmpty()) {
			throw invalid("Cannot " + drop + " in the same run that stops " + previousUsers + " using it: the generated"
					+ " SQL could drop the sequence first. Remove the uses in one migration and drop the sequence in"
					+ " the next");
		}
		schemas().forEach(s -> s.getSequences().removeIf(q -> q == sequence));
		note(Code.DROPPED, drop.toString(),
				"Removed from the candidate; SQL that the Schema does not hold, such as application queries, is not"
						+ " checked");
	}

	private List<Schema> baselineSchemas() {
		if (baseline instanceof final Catalog catalog) {
			return new ArrayList<>(catalog.getSchemas());
		}
		if (baseline instanceof final Schema schema) {
			return List.of(schema);
		}
		if (baseline instanceof final SchemaCollection collection) {
			return new ArrayList<>(collection);
		}
		return List.of();
	}

	/**
	 * Columns whose sequence or default names the sequence, and SQL bodies of
	 * views, triggers and routines that mention its name.
	 */
	private static List<String> sequenceUsers(final List<Schema> schemas, final Sequence sequence) {
		final Pattern word = Pattern.compile("(?i)(?<![\\w$])" + Pattern.quote(sequence.getName()) + "(?![\\w$])");
		final Predicate<Object> mentions = text -> {
			final String value = ExpressionTexts.text(text);
			return value != null && word.matcher(value).find();
		};
		final Set<String> users = new LinkedHashSet<>();
		for (final Schema schema : schemas) {
			for (final Table table : schema.getTables()) {
				for (final Column column : table.getColumns()) {
					if (sequence.getName().equalsIgnoreCase(column.getSequenceName())
							|| mentions.test(column.getDefaultValue()) || mentions.test(column.getFormula())) {
						users.add(name(table) + "." + column.getName());
					}
				}
			}
			for (final SchemaModelProperty property : SchemaUtils.getSchemaObjectProperties(Schema.class)) {
				if (!(property.getValue(schema) instanceof final AbstractDbObjectCollection<?> collection)
						|| collection == (Object) schema.getTables() || collection == (Object) schema.getSequences()) {
					continue;
				}
				for (final Object object : collection) {
					final boolean statement = object instanceof final dev.sqlapp.data.schemas.properties.StatementGetter s
							&& mentions.test(s.getStatement());
					final boolean definition = object instanceof final dev.sqlapp.data.schemas.properties.DefinitionGetter d
							&& mentions.test(d.getDefinition());
					if (statement || definition) {
						users.add(object.getClass().getSimpleName().toLowerCase(Locale.ROOT) + " "
								+ (object instanceof final dev.sqlapp.data.schemas.properties.NameProperty<?> named
										? named.getName()
										: object));
					}
				}
			}
		}
		return List.copyOf(users);
	}

	private List<ManagedSequence> sequenceScope() {
		final List<ManagedSequence> scope = new ArrayList<>();
		for (final SequenceSpec spec : sequences.values()) {
			scope.add(new ManagedSequence(spec.sequence.getCatalogName(), spec.sequence.getSchemaName(),
					spec.sequence.getName()));
		}
		for (final ManagedSequence managed : previous.sequences()) {
			final Sequence sequence = managedSequence(managed);
			if (sequence != null && sequences.containsKey(key(sequence))) {
				continue;
			}
			if (sequence != null) {
				note(Code.NO_LONGER_DECLARED, managed.displayName(),
						"The sequence is kept and stays managed; drop it explicitly or with completeScope");
				scope.add(managed);
			} else if (notes.stream().noneMatch(n -> n.code() == Code.DROPPED
					&& n.object().equalsIgnoreCase("drop sequence " + managed.displayName()))) {
				note(Code.NO_LONGER_EXISTS, managed.displayName(), "The managed sequence is not in the baseline");
			}
		}
		scope.sort(Comparator.comparing(ManagedSequence::displayName));
		return scope;
	}

	private ManagedScope scope() {
		final List<ManagedTable> scope = new ArrayList<>();
		for (final TableSpec spec : specs) {
			final ManagedTable managed = previous.find(spec.table).orElse(null);
			if (managed == null) {
				scope.add(
						new ManagedTable(spec.table.getCatalogName(), spec.table.getSchemaName(), spec.table.getName(),
								spec.columnNames(), List.copyOf(spec.constraintNames), List.copyOf(spec.indexNames)));
			} else {
				scope.add(retain(managed, spec.table, spec.columnNames(), spec.constraintNames, spec.indexNames));
			}
		}
		for (final ManagedTable managed : previous.tables()) {
			final Table table = managedTable(managed);
			if (table != null && spec(table) != null) {
				continue;
			}
			if (table != null) {
				note(Code.NO_LONGER_DECLARED, managed.displayName(),
						"The table is kept and stays managed; drop it" + " explicitly to remove it");
				scope.add(managed);
			} else if (notes.stream().noneMatch(
					n -> n.code() == Code.DROPPED && n.object().equals("drop table " + managed.displayName()))) {
				note(Code.NO_LONGER_EXISTS, managed.displayName(), "The managed table is not in the baseline");
			}
		}
		scope.sort(Comparator.comparing(ManagedTable::displayName));
		return new ManagedScope(scope, sequenceScope());
	}

	/** The declared names and the previously managed ones that still exist. */
	private ManagedTable retain(final ManagedTable managed, final Table table, final Iterable<String> columns,
			final Iterable<String> constraints, final Iterable<String> indexes) {
		final Map<String, String> renamed = new LinkedHashMap<>();
		declaration.renames.forTable(table).forEach(r -> renamed.put(r.from(), r.to()));
		final List<String> managedColumns = managed.columns().stream()
				.map(n -> table.getColumns().get(n) == null ? renamed.getOrDefault(n, n) : n).toList();
		return new ManagedTable(managed.catalog(), managed.schema(), managed.name(),
				retain(managed, columns, managedColumns, n -> table.getColumns().get(n) != null),
				retain(managed, constraints, managed.constraints(), n -> constraint(table, n) != null),
				retain(managed, indexes, managed.indexes(), n -> index(table, n) != null));
	}

	private List<String> retain(final ManagedTable managed, final Iterable<String> declared, final List<String> before,
			final Predicate<String> exists) {
		final List<String> names = new ArrayList<>();
		declared.forEach(names::add);
		for (final String name : before) {
			if (!contains(names, name) && exists.test(name)) {
				names.add(name);
				note(Code.NO_LONGER_DECLARED, managed.displayName() + "." + name,
						"The object is kept and stays managed; drop it explicitly to remove it");
			}
		}
		return names;
	}

	// ---- checks of the result
	// --------------------------------------------------------------

	private void checkRenames() {
		if (declaration.renames.isEmpty()) {
			return;
		}
		try {
			final ColumnRenameDeclarations.Check check = declaration.renames
					.check(baseline == null ? copy(null) : baseline, candidate);
			check.warnings().forEach(
					w -> note(Code.RENAME_NOT_APPLIED, w.declaration().toString(), w.code() + ": " + w.message()));
		} catch (final RenameDeclarationException e) {
			errors.add(e.getMessage());
		}
	}

	/** Compiles the runtime mappings against the candidate with the same rules. */
	private void checkBindings() {
		final SqlappJdbcClient.Builder client = SqlappJdbcClient.builder((ConnectionProvider) () -> {
			throw new IllegalStateException("Compiling a schema declaration never connects");
		}).schema(tables().toArray(Table[]::new));
		declaration.mappings.forEach(client::register);
		collect(client::build);
	}
}
