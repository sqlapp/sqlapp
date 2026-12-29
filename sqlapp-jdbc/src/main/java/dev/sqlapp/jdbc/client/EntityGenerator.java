/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static dev.sqlapp.jdbc.client.EntityGenerationResult.Code.*;
import static dev.sqlapp.jdbc.client.EntityGenerationResult.Severity.*;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.*;
import dev.sqlapp.jdbc.client.EntityGenerationResult.*;

/**
 * Generates mutable runtime bindings from Schema metadata. Reads no database,
 * modifies no Schema and creates no files. Only optional validationClasspath
 * entries are opened to resolve compiled custom types, without initialization.
 *
 * <pre>{@code
 * var result = EntityGenerator.generate(schema, EntityGenerationOptions.builder("example.entity").build());
 * // The caller decides whether and where to publish result.sources().
 * }</pre>
 */
public final class EntityGenerator {
	private EntityGenerator() {
	}

	/**
	 * @param input   non-null Catalog, Schema or SchemaCollection; never modified
	 * @param options package name and optional generation choices
	 * @return the complete successful source plan and warnings
	 * @throws EntityGenerationException all independent errors and collected
	 *                                   warnings, including zero selected tables
	 */
	public static EntityGenerationResult generate(final DbCommonObject<?> input,
			final EntityGenerationOptions options) {
		return new Generation(input, options).generate();
	}

	private static final class Generation {
		private static final Comparator<String> TEXT = Comparator.nullsFirst(Comparator.naturalOrder());
		private static final Comparator<Table> ORDER = Comparator.comparing(Table::getCatalogName, TEXT)
				.thenComparing(Table::getSchemaName, TEXT).thenComparing(Table::getName, TEXT);
		private final List<Diagnostic> diagnostics = new ArrayList<>();
		private final List<Table> all = new ArrayList<>();
		private final List<TableIdentity> unsupported = new ArrayList<>();
		private final Map<TableIdentity, Long> identityCounts = new HashMap<>();
		private final EntityGenerationOptions options;
		private final Map<DataType, String> types = new EnumMap<>(DataType.class);
		private final Set<Class<?>> converterTypes = SqlappConfig.getDefault().getConverters().getConverterMap().keySet();
		private final Map<Table, TableOverride> overrides = new java.util.IdentityHashMap<>();
		private final Set<Table> selected = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		private final List<SourceUnit> sources = new ArrayList<>();
		private final Map<String, Table> paths = new HashMap<>();
		private ClassLoader loader = EntityGenerator.class.getClassLoader();

		Generation(final DbCommonObject<?> input, final EntityGenerationOptions options) {
			this.options = options;
			final List<Schema> schemas = new ArrayList<>();
			if (input instanceof Catalog catalog)
				schemas.addAll(catalog.getSchemas());
			else if (input instanceof Schema schema)
				schemas.add(schema);
			else if (input instanceof SchemaCollection collection)
				schemas.addAll(collection);
			else
				error(INVALID_INPUT, null, null, "Supply a non-null Catalog, Schema or SchemaCollection; received "
						+ (input == null ? "null" : input.getClass().getSimpleName()));
			for (final Schema schema : schemas) {
				all.addAll(schema.getTables());
				all.addAll(schema.getViews());
				all.addAll(schema.getMaterializedViews());
				for (final var external : schema.getExternalTables())
					unsupported.add(
							new TableIdentity(external.getCatalogName(), external.getSchemaName(), external.getName()));
			}
			all.sort(ORDER);
			unsupported.sort(Comparator.comparing(TableIdentity::catalog, TEXT)
					.thenComparing(TableIdentity::schema, TEXT).thenComparing(TableIdentity::name, TEXT));
			java.util.stream.Stream.concat(all.stream().map(Generation::identity), unsupported.stream()).forEach(t -> {
				final Set<TableIdentity> keys = new HashSet<>();
				keys.add(new TableIdentity(null, null, t.name()));
				keys.add(new TableIdentity(null, t.schema(), t.name()));
				keys.add(new TableIdentity(t.catalog(), null, t.name()));
				keys.add(t);
				keys.forEach(key -> identityCounts.merge(key, 1L, Long::sum));
			});
		}

		private EntityGenerationResult generate() {
			if (options == null) {
				error(INVALID_OPTIONS, null, null, "Supply EntityGenerationOptions.builder(packageName).build()");
				fail();
			}
			if (!EntityGenerationNames.packageName(options.packageName()))
				error(INVALID_NAME, null, null, "Set packageName to a non-empty valid Java 25 package name");
			if (options.catalog() == null || options.schema() == null)
				error(INVALID_OPTIONS, null, null, "Set catalog/schema qualification to AUTO, ALWAYS or NEVER");
			for (final TypeMapping mapping : options.typeMappings()) {
				if (mapping.dataType() == null || mapping.javaType() == null)
					error(INVALID_OPTIONS, null, null, "typeMapping needs a DataType and Java type");
				else {
					if (types.putIfAbsent(mapping.dataType(), mapping.javaType()) != null)
						error(INVALID_OPTIONS, null, null, "Remove duplicate typeMapping for " + mapping.dataType());
					if (typeSyntax(mapping.javaType()) == null)
						error(INVALID_OPTIONS, null, null, "Invalid typeMappings." + mapping.dataType()
								+ "; supply a qualified Java type or array, without generic/source expressions");
				}
			}
			if (!options.hasTableSelection()) {
				for (final TableIdentity table : unsupported)
					diagnostics.add(new Diagnostic(WARNING, EXCLUDED_TABLE, table, null,
							"External table is not an ordinary table; select ordinary tables instead"));
				for (final Table table : all) {
					if (ordinary(table))
						selected.add(table);
					else
						warning(EXCLUDED_TABLE, table, null, "Excluded " + kind(table) + ": not an ordinary table");
				}
			} else
				for (final TableSelector selector : options.tables()) {
					final Table table = resolve(selector);
					if (table != null && !selected.add(table))
						error(INVALID_SELECTION, table, null, "Remove duplicate table selection");
				}
			for (final TableOverride override : options.overrides()) {
				if (override == null) {
					error(INVALID_OVERRIDE, null, null, "Supply a table override, not null");
					continue;
				}
				final Table table = resolve(override.table());
				if (table == null)
					continue;
				if (!selected.contains(table))
					error(INVALID_OVERRIDE, table, null, "Override must target a selected table");
				if (overrides.putIfAbsent(table, override) != null)
					error(INVALID_OVERRIDE, table, null,
							"Combine duplicate/conflicting overrides into one table override");
				for (final var entry : override.columns().entrySet()) {
					if (table.getColumns().stream().noneMatch(c -> Objects.equals(c.getName(), entry.getKey())))
						error(INVALID_OVERRIDE, table, entry.getKey(),
								"Override a literal column name that exists in this table");
					if (entry.getValue() == null)
						error(INVALID_OVERRIDE, table, entry.getKey(), "Supply column override choices, not null");
				}
			}
			if (selected.isEmpty())
				error(NO_TABLES, null, null, "Select at least one ordinary table; no empty source set is returned");
			// No generated-source I/O. The loader closes JAR resources deterministically.
			try (URLClassLoader custom = classLoader()) {
				loader = custom;
				for (final Table table : all)
					if (selected.contains(table))
						generateTable(table);
			} catch (final IOException e) {
				error(INVALID_OPTIONS, null, null,
						"Cannot close validationClasspath resources; check readable classpath entries");
			}
			fail();
			final FingerprintBuilder hash = new FingerprintBuilder().add((long) EntityGenerationResult.FORMAT_VERSION)
					.startList(sources.size());
			for (final SourceUnit source : sources) {
				hash.add(source.table().catalog()).add(source.table().schema()).add(source.table().name())
						.add(source.relativePath()).add(source.source());
				hash.startList(source.properties().size());
				for (final Property property : source.properties())
					hash.add(property.column()).add(property.javaType()).add(property.nullable())
							.add(property.writable());
			}
			hash.startList(diagnostics.size());
			for (final Diagnostic d : diagnostics)
				hash.add(d.code().name()).add(d.table() == null ? null : d.table().catalog())
						.add(d.table() == null ? null : d.table().schema())
						.add(d.table() == null ? null : d.table().name()).add(d.column()).add(d.message());
			return new EntityGenerationResult(sources, diagnostics, hash.sha256());
		}

		private URLClassLoader classLoader() {
			final List<URL> urls = new ArrayList<>();
			for (final var path : options.validationClasspath()) {
				try {
					urls.add(path.toUri().toURL());
				} catch (final java.net.MalformedURLException e) {
					error(INVALID_OPTIONS, null, null, "Supply valid validationClasspath locations");
				}
			}
			return new URLClassLoader(urls.toArray(URL[]::new), loader);
		}

		private static boolean ordinary(final Table table) {
			return table.getClass() == Table.class && table.getTableType() != Table.TableType.Temporary;
		}

		private static String kind(final Table table) {
			if (table.getClass() == Table.class)
				return "TableType." + table.getTableType().name();
			return table.getClass().getSimpleName().isEmpty() ? "Table subclass" : table.getClass().getSimpleName();
		}

		private Table resolve(final TableSelector selector) {
			if (selector == null || selector.name() == null || selector.name().isEmpty()) {
				error(INVALID_SELECTION, null, null,
						"Supply a literal table name with optional catalog/schema qualifiers");
				return null;
			}
			try {
				final Table table = EntityBinding.findTable(all, selector.name(), selector.schema(), selector.catalog(),
						"entity generation");
				if (table == null) {
					final var external = unsupported.stream()
							.filter(t -> Objects.equals(t.name(), selector.name())
									&& (selector.schema() == null || Objects.equals(t.schema(), selector.schema()))
									&& (selector.catalog() == null || Objects.equals(t.catalog(), selector.catalog())))
							.toList();
					if (!external.isEmpty())
						diagnostics.add(new Diagnostic(ERROR, UNSUPPORTED_TABLE, external.getFirst(), null,
								"External tables are unsupported; select an ordinary table instead"));
					else
						error(INVALID_SELECTION, null, null,
								"No table matches " + selector + "; use an existing qualified selector");
				}
				return table;
			} catch (final MappingException e) {
				error(INVALID_SELECTION, null, null,
						"Ambiguous table " + selector + "; specify catalog/schema/name to select one table");
				return null;
			}
		}

		private void generateTable(final Table table) {
			if (!ordinary(table)) {
				error(UNSUPPORTED_TABLE, table, null, "Select an ordinary table, not " + kind(table));
				return;
			}
			final TableOverride override = overrides.get(table);
			final String name = className(table, override);
			final TableIdentity mapping = qualify(table);
			final List<String> keys = primaryKeyColumns(table);
			final List<Property> properties = properties(table, override, keys);
			validateTypePackageCollisions(table, name, properties);
			if (diagnostics.stream().noneMatch(d -> d.severity() == ERROR)) {
				sources.add(new SourceUnit(identity(table), mapping, name,
						options.packageName().replace('.', '/') + "/" + name + ".java",
						render(name, mapping, properties), properties));
			}
		}

		private String className(final Table table, final TableOverride override) {
			if (table.getName() == null || table.getName().isEmpty()) {
				error(INVALID_INPUT, table, null, "Supply a non-empty exact table name in Schema metadata");
			}
			final String name = override != null && override.className() != null ? override.className()
					: EntityGenerationNames.camel(table.getName(), false);
			if (!EntityGenerationNames.typeIdentifier(name)) {
				error(INVALID_NAME, table, null, "Invalid Java 25 class name [" + name + "]; set className explicitly");
			}
			final String path = options.packageName() + "." + name;
			final Table conflict = paths.putIfAbsent(EntityGenerationNames.portable(path), table);
			if (conflict != null) {
				error(NAME_COLLISION, table, null,
						"Class/output path collides with " + identity(conflict) + "; override className");
			}
			return name;
		}

		private List<String> primaryKeyColumns(final Table table) {
			final List<String> keys = table.getPrimaryKeyConstraint() == null ? List.of()
					: table.getPrimaryKeyConstraint().getColumns().stream().map(c -> c.getName()).toList();
			if (keys.isEmpty()) {
				warning(NO_PRIMARY_KEY, table, null,
						"No primary key: primary-key update/delete are unavailable; read/insert remain available");
			}
			return keys;
		}

		private List<Property> properties(final Table table, final TableOverride override, final List<String> keys) {
			final List<Property> properties = new ArrayList<>();
			final Set<String> fields = new HashSet<>();
			final Set<String> methods = new HashSet<>();
			final boolean identity = table.getColumns().stream().anyMatch(Column::isIdentity);
			for (final Column column : table.getColumns()) {
				final ColumnOverride choice = override == null ? null : override.columns().get(column.getName());
				final int key = keys.indexOf(column.getName());
				if (omitColumn(table, column, choice, key)) {
					continue;
				}
				final String property = propertyName(table, column, choice, fields, methods);
				final boolean generated = generation(table, column, choice, identity);
				writeWarnings(table, column, choice, property, generated);
				final String explicit = choice != null && choice.javaType() != null ? choice.javaType()
						: types.get(column.getDataType());
				final boolean json = choice != null && Boolean.TRUE.equals(choice.json());
				final boolean ignoreUnknown = choice != null && Boolean.TRUE.equals(choice.ignoreUnknownProperties());
				if (!json && choice != null && choice.ignoreUnknownProperties() != null) {
					error(INVALID_OVERRIDE, table, column.getName(), "ignoreUnknownProperties requires json=true");
				}
				final String javaType = json ? jsonType(table, column, explicit, key, generated, ignoreUnknown)
						: javaType(table, column, explicit);
				properties.add(new Property(column.getName(), property, javaType, key < 0 ? null : key, generated,
						!EntityBinding.isReadOnlyColumn(column), !column.isNotNull(), json, ignoreUnknown));
			}
			if (properties.isEmpty()) {
				error(NO_MAPPED_COLUMNS, table, null, "Retain at least one mapped column");
			}
			return properties;
		}

		private boolean omitColumn(final Table table, final Column column, final ColumnOverride choice, final int key) {
			if (choice != null && choice.exclude()) {
				if (key >= 0) {
					error(INVALID_OVERRIDE, table, column.getName(),
							"Cannot exclude a primary-key column; retain the whole primary key");
				}
				if (choice.propertyName() != null || choice.javaType() != null || choice.generated() != null
						|| choice.json() != null || choice.ignoreUnknownProperties() != null) {
					error(INVALID_OVERRIDE, table, column.getName(),
							"exclude=true cannot be combined with other column overrides");
				}
				warning(EXCLUDED_COLUMN, table, column.getName(),
						"Excluded: omitted on insert and left unchanged on update" + (column.isNotNull()
								&& column.getDefaultValue() == null && !EntityBinding.isReadOnlyColumn(column)
								&& !column.isIdentity() && column.getSequenceName() == null
										? "; NOT NULL without a default may make inserts fail"
										: ""));
				return true;
			}
			if (!column.isHidden()) {
				return false;
			}
			if (key < 0 && choice == null) {
				warning(HIDDEN_COLUMN_EXCLUDED, table, column.getName(),
						"Hidden column excluded by default: SELECT * omits it. It is omitted on insert and left unchanged "
								+ "on update; database defaults/constraints apply. Use a column override to include it explicitly");
				return true;
			}
			warning(HIDDEN_COLUMN_INCLUDED, table, column.getName(),
					"Mapped hidden column: SELECT * omits it. Read this entity with an explicit projection containing "
							+ "this column; primary-key columns are always retained");
			return false;
		}

		private String propertyName(final Table table, final Column column, final ColumnOverride choice,
				final Set<String> fields, final Set<String> methods) {
			if (column.getName() == null || column.getName().isEmpty()) {
				error(INVALID_INPUT, table, column.getName(),
						"Supply a non-empty exact column name in Schema metadata");
			}
			final String property = choice != null && choice.propertyName() != null ? choice.propertyName()
					: EntityGenerationNames.camel(column.getName(), true);
			if (!EntityGenerationNames.identifier(property)) {
				error(INVALID_NAME, table, column.getName(),
						"Invalid property [" + property + "]; override propertyName");
			}
			final String suffix = EntityGenerationNames.first(property, true);
			if (EntityGenerationNames.identifier(property) && (!fields.add(property) || !methods.add("get" + suffix)
					|| !methods.add("set" + suffix) || suffix.equals("Class"))) {
				error(NAME_COLLISION, table, column.getName(), "Property/accessor collision [" + property
						+ "]; override propertyName (getClass is reserved by Object)");
			}
			return property;
		}

		private static boolean schemaGenerated(final Column column) {
			return column.isIdentity() || column.getSequenceName() != null;
		}

		private boolean generation(final Table table, final Column column, final ColumnOverride choice,
				final boolean identity) {
			final boolean inferred = schemaGenerated(column);
			boolean generated = inferred || choice != null && Boolean.TRUE.equals(choice.generated());
			if (inferred && choice != null && Boolean.FALSE.equals(choice.generated())) {
				error(INVALID_OVERRIDE, table, column.getName(),
						"generated=false cannot negate Schema identity/sequence generation; remove that override");
			}
			if (column.getDataType() == DataType.ROWVERSION) {
				if (choice != null && choice.generated() != null) {
					error(INVALID_OVERRIDE, table, column.getName(), "ROWVERSION rejects every generated override; "
							+ "remove generated and select again to read its value");
				}
				generated = false;
				warning(ROWVERSION, table, column.getName(),
						"Read-only byte[]: select reads it; insert/update do not refresh it. No DbGenerated or optimistic locking");
			} else if (column.getFormula() != null) {
				warning(COMPUTED_COLUMN, table, column.getName(),
						"Readable computed column; omitted from writes without needing DbGenerated");
			}
			if (generated) {
				generationWarnings(table, column, inferred, identity);
			}
			return generated;
		}

		private void generationWarnings(final Table table, final Column column, final boolean inferred,
				final boolean identity) {
			warning(GENERATED_VALUE_RETRIEVAL, table, column.getName(),
					"Generated-value retrieval is dialect-dependent; verify write-back on the target database");
			if (!inferred) {
				warning(TREE_GENERATED_COLUMN, table, column.getName(),
						"Tree writes reject generated columns without identity/sequence metadata");
				if (identity) {
					warning(IDENTITY_WITH_OTHER_GENERATED, table, column.getName(), "With an identity and another "
							+ "generated property, a single GENERATED_KEYS column may cause GENERATED_VALUES failure");
				}
			}
		}

		private void writeWarnings(final Table table, final Column column, final ColumnOverride choice,
				final String property, final boolean generated) {
			if (EntityBinding.isReadOnlyColumn(column)) {
				return;
			}
			if (!generated && column.getDefaultValue() != null) {
				warning(DATABASE_DEFAULT, table, column.getName(),
						(column.isNotNull() ? "NOT NULL DEFAULT: " : "Database default: ")
								+ "a mapped null writes SQL NULL. Use defaultWhenNull(\"" + property
								+ "\") or useDatabaseDefault(\"" + property
								+ "\") explicitly for insert defaults; ordinary updates still write mapped values");
			}
			if (column.getDataType() != null && column.getDataType().isAutoIncrementable() && !schemaGenerated(column)
					&& (choice == null || choice.generated() == null)) {
				warning(AUTO_INCREMENT_TYPE_WITHOUT_GENERATION, table, column.getName(),
						"Auto-incrementable SQL type without identity/sequence metadata: a mapped null writes SQL NULL "
								+ "on insert. Generation is not inferred from the type; confirm metadata or explicitly set "
								+ "generated for a database-generated value");
			}
		}

		private void validateTypePackageCollisions(final Table table, final String name,
				final List<Property> properties) {
			final Set<String> roots = new HashSet<>(List.of("dev", "java"));
			for (final Property property : properties) {
				if (property.javaType() != null) {
					for (final String type : property.javaType().split("[<>,\\s]+")) {
						final int dot = type.indexOf('.');
						if (dot >= 0) {
							roots.add(type.substring(0, dot));
						}
					}
				}
			}
			if (roots.contains(name)) {
				error(NAME_COLLISION, table, null,
						"Class name shadows a package used by fully qualified types/annotations; override className");
			}
		}

		private TableIdentity qualify(final Table table) {
			String catalog = options.catalog() == Qualification.ALWAYS ? nonempty(table.getCatalogName()) : null;
			String schema = options.schema() == Qualification.ALWAYS ? nonempty(table.getSchemaName()) : null;
			if (matches(table.getName(), schema, catalog) != 1 && options.schema() == Qualification.AUTO)
				schema = nonempty(table.getSchemaName());
			if (matches(table.getName(), schema, catalog) != 1 && options.catalog() == Qualification.AUTO)
				catalog = nonempty(table.getCatalogName());
			if (matches(table.getName(), schema, catalog) != 1)
				error(AMBIGUOUS_QUALIFICATION, table, null,
						"Annotation is ambiguous in the whole input; allow/force catalog and schema qualification or use a runtime EntityMapping");
			return new TableIdentity(catalog, schema, table.getName());
		}

		private long matches(final String name, final String schema, final String catalog) {
			return identityCounts.getOrDefault(new TableIdentity(catalog, schema, name), 0L);
		}

		private static String nonempty(final String value) {
			return value == null || value.isEmpty() ? null : value;
		}

		private static TableIdentity identity(final Table table) {
			return new TableIdentity(table.getCatalogName(), table.getSchemaName(), table.getName());
		}

		private static String defaultJavaType(final Column column) {
			final DataType type = column.getDataType();
			if (type == null || type == DataType.ARRAY || type == DataType.STRUCT || column.getArrayDimension() > 0) {
				return null;
			}
			return switch (type) {
			case DATE -> "java.time.LocalDate";
			case TIME -> "java.time.LocalTime";
			case TIMESTAMP, DATETIME, SMALLDATETIME -> "java.time.LocalDateTime";
			case TIME_WITH_TIMEZONE -> "java.time.OffsetTime";
			case TIMESTAMP_WITH_TIMEZONE -> "java.time.OffsetDateTime";
			default -> type.getDefaultClass() == null ? null : type.getDefaultClass().getCanonicalName();
			};
		}

		private String jsonType(final Table table, final Column column, final String explicit, final int key,
				final boolean generated, final boolean ignoreUnknown) {
			try {
				if (key >= 0 || generated) {
					throw new IllegalArgumentException("JSON properties cannot be primary keys or generated values");
				}
				JsonPropertyCodec.checkColumn(column, identity(table) + "." + column.getName());
				final String type = explicit == null ? defaultJavaType(column) : explicit;
				final var resolved = EntityGenerationJsonType.parse(type, this::resolveType, this::accessible);
				if (resolved.type() == null) {
					warning(UNVERIFIED_TYPE, table, column.getName(), "JSON type " + resolved.source()
							+ " is unresolved; compile with the custom type and verify JSON binding, or supply validationClasspath");
				} else {
					JsonPropertyCodec.validateGeneratedType(resolved.type(), ignoreUnknown);
				}
				return resolved.source();
			} catch (final IllegalArgumentException | MappingException e) {
				error(INCOMPATIBLE_TYPE, table, column.getName(), e.getMessage()
						+ "; correct json/javaType or retain ordinary scalar mapping");
				return null;
			}
		}

		private String javaType(final Table table, final Column column, final String explicit) {
			String type = explicit;
			if (type == null) {
				final DataType dt = column.getDataType();
				if (dt == null || dt == DataType.ARRAY || dt == DataType.STRUCT || column.getArrayDimension() > 0) {
					error(UNSUPPORTED_TYPE, table, column.getName(),
							"SQL type " + dt + " (" + column.getDataTypeName()
									+ ") has no automatic Java type; set columns[" + column.getName()
									+ "].javaType or exclude=true");
					return null;
				}
				type = defaultJavaType(column);
			}
			type = typeSyntax(type);
			if (type == null) {
				error(UNSUPPORTED_TYPE, table, column.getName(),
						"SQL type " + column.getDataType() + " (" + column.getDataTypeName()
								+ "): supply a qualified Java type or array in javaType/typeMappings, or exclude=true");
				return null;
			}
			if (column.getDataType() == DataType.ROWVERSION && !type.equals("byte[]")) {
				error(INCOMPATIBLE_TYPE, table, column.getName(),
						"ROWVERSION must map to byte[]; remove or correct the javaType/typeMappings override");
				return null;
			}
			final Class<?> resolved = resolveType(type);
			if (resolved == null) {
				warning(UNVERIFIED_TYPE, table, column.getName(), "Type " + type
						+ " is unresolved; compile with the custom type and verify runtime conversion, or supply validationClasspath");
				return type;
			}
			// EnumArrayConverter inspects constants and would initialize the enum. Inspect
			// metadata only here.
			final boolean enumType = resolved.isEnum() || resolved.isArray() && resolved.getComponentType().isEnum();
			final boolean convertible = enumType || converterTypes.contains(resolved)
					|| converterTypes.stream().anyMatch(typeClass -> typeClass.isAssignableFrom(resolved));
			if (!accessible(resolved) || resolved.getCanonicalName() == null
					|| explicit == null && (resolved == Object.class || resource(resolved) || !convertible)) {
				error(explicit == null ? UNSUPPORTED_TYPE : INCOMPATIBLE_TYPE, table, column.getName(),
						"SQL type " + column.getDataType() + " (" + column.getDataTypeName() + ") with Java type "
								+ type + " cannot be used as a public scalar binding; set columns[" + column.getName()
								+ "].javaType to a supported type or exclude=true");
				return null;
			}
			if (column.getDataType() == DataType.ROWVERSION && resolved != byte[].class) {
				error(INCOMPATIBLE_TYPE, table, column.getName(),
						"ROWVERSION must map to byte[]; remove or correct the javaType/typeMappings override");
				return null;
			}
			final boolean sameDefault = convertible && resolved != Object.class && !resource(resolved)
					&& Objects.equals(resolved.getCanonicalName(), typeSyntax(defaultJavaType(column)));
			if (sameDefault) {
				return resolved.getCanonicalName();
			}
			if (explicit != null && resource(resolved))
				warning(UNVERIFIED_TYPE, table, column.getName(), "Explicit driver-owned JDBC resource " + type
						+ ": verify connection/resource lifetime and write conversion; prefer byte[]/String value types where possible");
			else if (explicit != null && resolved == Object.class)
				warning(UNVERIFIED_TYPE, table, column.getName(),
						"Explicit generic Object: verify actual driver values and read/write conversion; prefer a concrete javaType");
			else if (explicit != null && !(resolved.isEnum() && column.getDataType() != null
					&& (column.getDataType().isCharacter() || column.getDataType() == DataType.ENUM)))
				warning(UNVERIFIED_TYPE, table, column.getName(), "Type " + type + (convertible
						? " resolves and has a converter; lossless conversion for this SQL type is unverified until binding tests"
						: " resolves but has no known default converter; supply a matching runtime converter/driver mapping and verify CRUD"));
			return resolved.getCanonicalName();
		}

		private static boolean resource(final Class<?> c) {
			if (c.isArray())
				return resource(c.getComponentType());
			return java.sql.Blob.class.isAssignableFrom(c) || java.sql.Clob.class.isAssignableFrom(c)
					|| java.sql.Array.class.isAssignableFrom(c) || java.sql.Struct.class.isAssignableFrom(c)
					|| java.sql.Ref.class.isAssignableFrom(c) || java.sql.SQLXML.class.isAssignableFrom(c)
					|| java.sql.ResultSet.class.isAssignableFrom(c) || java.io.InputStream.class.isAssignableFrom(c)
					|| java.io.Reader.class.isAssignableFrom(c);
		}

		private boolean accessible(final Class<?> type) {
			if (type.isArray())
				return accessible(type.getComponentType());
			if (type.isPrimitive())
				return true;
			for (Class<?> c = type; c != null; c = c.getEnclosingClass()) {
				if (Modifier.isPrivate(c.getModifiers()))
					return false;
				if (!Modifier.isPublic(c.getModifiers()) && !c.getPackageName().equals(options.packageName()))
					return false;
			}
			return true;
		}

		private Class<?> resolveType(final String type) {
			if (type.endsWith("[]")) {
				final String base = type.substring(0, type.length() - 2);
				final Class<?> c = primitive(base) != null ? primitive(base) : resolveType(base);
				return c == null ? null : c.arrayType();
			}
			String candidate = type;
			while (true) {
				try {
					return Class.forName(candidate, false, loader);
				} catch (final ClassNotFoundException | LinkageError e) {
					final int dot = candidate.lastIndexOf('.');
					if (dot < 0)
						return null;
					candidate = candidate.substring(0, dot) + "$" + candidate.substring(dot + 1);
				}
			}
		}

		private static Class<?> primitive(final String type) {
			return switch (type) {
			case "byte" -> byte.class;
			case "short" -> short.class;
			case "int" -> int.class;
			case "long" -> long.class;
			case "float" -> float.class;
			case "double" -> double.class;
			case "boolean" -> boolean.class;
			case "char" -> char.class;
			default -> null;
			};
		}

		private static String typeSyntax(final String type) {
			if (type == null)
				return null;
			String base = type;
			int arrays = 0;
			while (base.endsWith("[]")) {
				arrays++;
				base = base.substring(0, base.length() - 2);
			}
			final Class<?> primitive = primitive(base);
			if (primitive == null) {
				if (!base.contains("."))
					return null;
				final String[] segments = base.split("\\.", -1);
				for (int i = 0; i < segments.length; i++)
					if (!(i == segments.length - 1 ? EntityGenerationNames.typeIdentifier(segments[i])
							: EntityGenerationNames.identifier(segments[i])))
						return null;
			} else if (arrays == 0)
				base = switch (base) {
				case "byte" -> "java.lang.Byte";
				case "short" -> "java.lang.Short";
				case "int" -> "java.lang.Integer";
				case "long" -> "java.lang.Long";
				case "float" -> "java.lang.Float";
				case "double" -> "java.lang.Double";
				case "boolean" -> "java.lang.Boolean";
				default -> "java.lang.Character";
				};
			return base + "[]".repeat(arrays);
		}

		private String render(final String name, final TableIdentity mapping, final List<Property> properties) {
			final StringBuilder b = new StringBuilder("package ").append(options.packageName()).append(";\n\n")
					.append("@dev.sqlapp.jdbc.client.DbTable(value = ")
					.append(EntityGenerationNames.literal(mapping.name()));
			if (mapping.schema() != null)
				b.append(", schema = ").append(EntityGenerationNames.literal(mapping.schema()));
			if (mapping.catalog() != null)
				b.append(", catalog = ").append(EntityGenerationNames.literal(mapping.catalog()));
			b.append(")\npublic class ").append(name).append(" {\n\n");
			for (final Property p : properties) {
				b.append("    @dev.sqlapp.jdbc.client.DbColumn(").append(EntityGenerationNames.literal(p.column()))
						.append(")\n");
				if (p.idOrder() != null)
					b.append("    @dev.sqlapp.jdbc.client.DbId(order = ").append(p.idOrder()).append(")\n");
				if (p.json()) {
					b.append("    @dev.sqlapp.jdbc.client.DbJson");
					if (p.ignoreUnknownProperties()) {
						b.append("(ignoreUnknownProperties = true)");
					}
					b.append('\n');
				}
				if (p.generated())
					b.append("    @dev.sqlapp.jdbc.client.DbGenerated\n");
				b.append("    private ").append(p.javaType()).append(' ').append(p.name()).append(";\n\n");
			}
			b.append("    public ").append(name).append("() {\n    }\n");
			for (final Property p : properties) {
				final String suffix = EntityGenerationNames.first(p.name(), true);
				b.append("\n    public ").append(p.javaType()).append(" get").append(suffix)
						.append("() {\n        return ").append(p.name()).append(";\n    }\n\n    public void set")
						.append(suffix).append('(').append(p.javaType()).append(" value) {\n        this.")
						.append(p.name()).append(" = value;\n    }\n");
			}
			return b.append("}\n").toString();
		}

		private void error(final Code code, final Table table, final String column, final String message) {
			diagnostics.add(new Diagnostic(ERROR, code, table == null ? null : identity(table), column, message));
		}

		private void warning(final Code code, final Table table, final String column, final String message) {
			diagnostics.add(new Diagnostic(WARNING, code, table == null ? null : identity(table), column, message));
		}

		private void fail() {
			if (diagnostics.stream().anyMatch(d -> d.severity() == ERROR))
				throw new EntityGenerationException(diagnostics);
		}
	}
}
