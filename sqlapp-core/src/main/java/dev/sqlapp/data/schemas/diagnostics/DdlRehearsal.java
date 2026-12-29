/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Cleanup;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementOutcome;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementResult;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Status;

/**
 * Runs a migration on an isolated, disposable database: creates the schema
 * before the change, runs the migration statements one by one, reads the result
 * back and compares it with the schema after the change.
 * <p>
 * Every schema named by the two models must be empty (or missing) in the target
 * before anything runs; objects the rehearsal did not create are never dropped.
 * Product-specific SQL comes from the dialect of the connection.
 * </p>
 */
public final class DdlRehearsal {

	/** Source of statements generated from the Schema models. */
	public static final String GENERATED = "GENERATED";

	private DdlRehearsal() {
	}

	/**
	 * Rehearses the change from {@code before} to {@code after}.
	 *
	 * @param before  the schema before the change: a {@link Catalog} or a
	 *                {@link Schema}
	 * @param after   the schema after the change, of the same type
	 * @param options the target database and settings
	 * @throws DiagnosticConfigurationException when the inputs do not fit or the
	 *                                          target is not empty or not the
	 *                                          modeled product
	 * @throws DdlRehearsalException            when the connection or reading the
	 *                                          schema back fails
	 */
	public static DdlRehearsalResult run(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final DdlRehearsalOptions options) {
		return run(before, after, options, connection -> DialectResolver.getInstance().getDialect(connection));
	}

	// Package-private seam for exercising safety checks with deliberately inconsistent readers.
	static DdlRehearsalResult run(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final DdlRehearsalOptions options, final java.util.function.Function<Connection, Dialect> resolver) {
		Objects.requireNonNull(before, "before");
		Objects.requireNonNull(after, "after");
		Objects.requireNonNull(options, "options");
		if (before.getClass() != after.getClass() || !(before instanceof Catalog || before instanceof Schema)) {
			throw new DiagnosticConfigurationException("A rehearsal needs two catalogs or two schemas, but got "
					+ before.getClass().getSimpleName() + " and " + after.getClass().getSimpleName() + ".");
		}
		final Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final Connection connection;
		try {
			connection = options.dataSource().getConnection();
		} catch (final SQLException e) {
			throw new DdlRehearsalException("The rehearsal cannot connect: " + e.getMessage(), e);
		}
		try {
			connection.setAutoCommit(true);
			return new Run(connection, before, after, options, startedAt, resolver).execute();
		} catch (final SQLException e) {
			throw new DdlRehearsalException("The rehearsal failed: " + e.getMessage(), e);
		} finally {
			try {
				connection.close();
			} catch (final SQLException ignored) {
				// Every statement ran with auto-commit; nothing is pending.
			}
		}
	}

	private static final class Run {
		private final Connection connection;
		private DbCommonObject<?> before;
		private DbCommonObject<?> after;
		private final DdlRehearsalOptions options;
		private final Instant startedAt;
		private Dialect dialect;
		private String catalogName;
		/** Target schemas by name, in model order. */
		private final Map<String, Boolean> schemas = new LinkedHashMap<>();
		private final List<String> createdSchemas = new ArrayList<>();
		private final Set<String> confirmedMissingSchemas = new java.util.LinkedHashSet<>();
		private final java.util.function.Function<Connection, Dialect> resolver;

		Run(final Connection connection, final DbCommonObject<?> before, final DbCommonObject<?> after,
				final DdlRehearsalOptions options, final Instant startedAt,
				final java.util.function.Function<Connection, Dialect> resolver) {
			this.connection = connection;
			this.before = before;
			this.after = after;
			this.options = options;
			this.startedAt = startedAt;
			this.resolver = resolver;
		}

		DdlRehearsalResult execute() throws SQLException {
			final DdlRehearsalResult.Database database = checkTarget();
			// Generate SQL for the connected product and version; the inputs stay
			// unchanged.
			before = withDialect(before);
			after = withDialect(after);
			final SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
			final EqualsHandler equalsHandler = equalsHandler();
			final List<StatementResult> setup = new ArrayList<>();
			final List<StatementResult> statements = new ArrayList<>();
			Status status = null;
			String reason = null;
			SchemaDriftResult drift = null;
			DbCommonObject<?> normalized = null;
			Cleanup cleanup = Cleanup.KEPT;
			String cleanupMessage = null;
			try {
				// CREATE_BEFORE
				final List<RehearsalStatement> createBefore = new ArrayList<>();
				for (final Map.Entry<String, Boolean> schema : schemas.entrySet()) {
					if (confirmedMissingSchemas.contains(schema.getKey())) {
						for (final SqlOperation operation : registry.createSql(emptySchema(schema.getKey()),
								SqlType.CREATE)) {
							createBefore.add(new RehearsalStatement("CREATE_SCHEMA", operation.getSqlText()));
						}
						createdSchemas.add(schema.getKey());
					}
				}
				createBefore.addAll(diffSql(registry, empty(before), before, equalsHandler, "CREATE_BEFORE"));
				if (!runAll(createBefore, setup)) {
					status = Status.INDETERMINATE;
					reason = "The schema before the change could not be created, so the migration was not tried: "
							+ setup.getLast().message();
				} else {
					// APPLY
					final List<RehearsalStatement> migration = options.statements() != null ? options.statements()
							: diffSql(registry, before, after, equalsHandler, GENERATED);
					if (!runAll(migration, statements)) {
						status = Status.FAILED;
						reason = "A statement failed: "
								+ statements.stream().filter(s -> s.outcome() == StatementOutcome.FAILED).findFirst()
										.orElseThrow().message();
					}
				}
				// READ_BACK (also for the cleanup)
				normalized = readBack();
				if (status == null) {
					// COMPARE
					drift = SchemaDriftAnalyzer.analyze(after, normalized, SchemaDriftOptions.defaults()
							.withUnsetExpectedMatches(true).withPolicy(options.driftPolicy()).withInputNotes(List.of(
									"Actual schema read back " + "from the rehearsal database after the migration.")));
					if (drift.policyPassed()) {
						status = Status.PASSED;
						reason = "Every statement succeeded and the database matches the schema after the change.";
					} else {
						status = Status.FAILED;
						reason = "The database after the migration does not match the schema after the change.";
					}
				}
			} finally {
				if (options.keepObjects()) {
					cleanup = Cleanup.KEPT;
				} else {
					cleanupMessage = cleanUp(registry);
					cleanup = cleanupMessage == null ? Cleanup.DROPPED : Cleanup.FAILED;
				}
			}
			final boolean policyPassed = status == Status.PASSED
					|| (status == Status.INDETERMINATE && !options.failOnIndeterminate());
			return new DdlRehearsalResult(status, reason, database, setup, statements, drift, normalized,
					createdSchemas, cleanup, cleanupMessage, policyPassed);
		}

		// ---------------------------------------------------------- CHECK_TARGET

		private DdlRehearsalResult.Database checkTarget() throws SQLException {
			final DatabaseMetaData metaData = connection.getMetaData();
			final String productName = metaData.getDatabaseProductName() == null ? ""
					: metaData.getDatabaseProductName().strip();
			final List<String> warnings = new ArrayList<>();
			final String modeled = productName(before);
			if (modeled == null) {
				warnings.add("The Schema model records no product; the rehearsal used " + productName + ".");
			} else if (!modeled.equalsIgnoreCase(productName)) {
				throw new DiagnosticConfigurationException(
						"The rehearsal database is " + productName + ", but the Schema model is for " + modeled
								+ ". Rehearse on the product that the change " + "will be applied to.");
			}
			final Integer major = majorVersion(before);
			if (major != null && major != metaData.getDatabaseMajorVersion()) {
				warnings.add("The rehearsal database version " + metaData.getDatabaseMajorVersion() + "."
						+ metaData.getDatabaseMinorVersion() + " differs from the modeled major version " + major
						+ ".");
			}
			dialect = resolver.apply(connection);
			if (before instanceof Catalog from && after instanceof Catalog to) {
				final List<String> changed = changedServerObjects(from, to);
				if (!changed.isEmpty()) {
					warnings.add("Changes of " + String.join(", ", changed)
							+ " are not rehearsed: they belong to the server, not to the rehearsed schemas.");
				}
			}
			catalogName = before instanceof Catalog catalog && catalog.getName() != null ? catalog.getName()
					: dialect.getCatalogReader().getCurrentCatalogName(connection);
			for (final DbCommonObject<?> model : List.of(before, after)) {
				for (final Schema schema : schemasOf(model)) {
					final String name = schema.getName() != null ? schema.getName() : connection.getSchema();
					if (name == null) {
						throw new DiagnosticConfigurationException(
								"The schema has no name and the connection has no current schema.");
					}
					schemas.putIfAbsent(name, Boolean.FALSE);
				}
			}
			schemas.putAll(new DisposableSchemaScope(connection, dialect, catalogName).checkEmpty(schemas.keySet()));
			schemas.forEach((name, existed) -> { if (!existed) confirmedMissingSchemas.add(name); });
			return new DdlRehearsalResult.Database(productName, metaData.getDatabaseProductVersion(),
					startedAt.toString(), warnings);
		}

		// ---------------------------------------------------------- statements

		private List<RehearsalStatement> diffSql(final SqlFactoryRegistry registry, final DbCommonObject<?> from,
				final DbCommonObject<?> to, final EqualsHandler equalsHandler, final String source) {
			final DbObjectDifference difference = diff(from, to, equalsHandler);
			final List<RehearsalStatement> result = new ArrayList<>();
			if (difference == null) {
				return result;
			}
			final SqlFactory<?> factory = registry.getSqlFactory(difference);
			if (factory == null) {
				throw new DiagnosticConfigurationException(
						"The dialect " + dialect.getProductName() + " cannot generate the diff SQL.");
			}
			for (final SqlOperation operation : factory.createDiffSql(difference)) {
				if (operation.getSqlText() != null && !operation.getSqlText().isBlank()) {
					result.add(new RehearsalStatement(source, operation.getSqlText()));
				}
			}
			return result;
		}

		@SuppressWarnings({ "unchecked", "rawtypes" })
		private static DbObjectDifference diff(final DbCommonObject<?> from, final DbCommonObject<?> to,
				final EqualsHandler equalsHandler) {
			final DbObjectDifference difference = ((dev.sqlapp.data.schemas.DbObject) from)
					.diff((dev.sqlapp.data.schemas.DbObject) to, equalsHandler);
			return difference;
		}

		/** Runs the statements until one fails; the rest are NOT_RUN. */
		private boolean runAll(final List<RehearsalStatement> list, final List<StatementResult> results) {
			boolean ok = true;
			int index = 1;
			for (final RehearsalStatement statement : list) {
				if (!ok) {
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.NOT_RUN, null, null, null));
					continue;
				}
				final long start = System.nanoTime();
				try (Statement jdbc = connection.createStatement()) {
					if (options.statementTimeoutSeconds() != null) {
						jdbc.setQueryTimeout(options.statementTimeoutSeconds());
					}
					jdbc.execute(statement.sql());
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.SUCCEEDED, null, null, elapsed(start)));
				} catch (final SQLException e) {
					ok = false;
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.FAILED, e.getSQLState(), e.getMessage(), elapsed(start)));
				}
			}
			return ok;
		}

		private static long elapsed(final long start) {
			return (System.nanoTime() - start) / 1_000_000L;
		}

		// ---------------------------------------------------------- READ_BACK

		private DbCommonObject<?> readBack() {
			try {
				if (after instanceof Schema schema) {
					final String name = schema.getName() != null ? schema.getName() : connection.getSchema();
					final Schema read = read(name);
					return read != null ? read : product(new Schema(name));
				}
				final Catalog catalog = product(new Catalog(((Catalog) after).getName()));
				for (final String name : schemas.keySet()) {
					final Schema read = read(name);
					if (read != null) {
						catalog.getSchemas().add(read);
					}
				}
				return catalog;
			} catch (final SQLException e) {
				throw new DdlRehearsalException("The rehearsal database could not be read back: " + e.getMessage(), e);
			}
		}

		private Schema read(final String schemaName) throws SQLException {
			final Schema schema = new DisposableSchemaScope(connection, dialect, catalogName).read(schemaName);
			return schema == null ? null : product(schema);
		}

		private <T extends DbCommonObject<?>> T product(final T object) throws SQLException {
			final DatabaseMetaData metaData = connection.getMetaData();
			final var reported = new dev.sqlapp.data.schemas.ProductVersionInfo()
					.setName(metaData.getDatabaseProductName()).setMajorVersion(metaData.getDatabaseMajorVersion())
					.setMinorVersion(metaData.getDatabaseMinorVersion());
			final var recorded = dialect == null ? reported : dialect.getRecordedProductVersionInfo(reported);
			if (object instanceof Catalog catalog) {
				catalog.setProductName(recorded.getName());
				catalog.setProductMajorVersion(recorded.getMajorVersion());
				catalog.setProductMinorVersion(recorded.getMinorVersion());
			} else if (object instanceof Schema schema && schema.getProductName() == null) {
				schema.setProductName(recorded.getName());
				schema.setProductMajorVersion(recorded.getMajorVersion());
				schema.setProductMinorVersion(recorded.getMinorVersion());
			}
			return object;
		}

		// ---------------------------------------------------------- CLEANUP

		/**
		 * Drops what the rehearsal created; returns the failure, or {@code null}.
		 * Objects are dropped in passes until none is left, so that dependent objects
		 * (views, foreign keys) do not need an order of their own.
		 */
		private String cleanUp(final SqlFactoryRegistry registry) {
			return new DisposableSchemaScope(connection, dialect, catalogName)
					.cleanUp(schemas.keySet(), createdSchemas.stream().filter(confirmedMissingSchemas::contains).toList(), this::runAll);
		}

		// ---------------------------------------------------------- models

		private DbCommonObject<?> withDialect(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				final Catalog clone = catalog.clone();
				serverObjects(clone).values().forEach(List::clear);
				return clone.setDialect(dialect);
			}
			return ((Schema) model).clone().setDialect(dialect);
		}

		/**
		 * Table spaces, users, roles and privileges belong to the server, not to the
		 * rehearsed schemas: they usually exist already and the cleanup does not drop
		 * them.
		 */
		private static Map<String, List<?>> serverObjects(final Catalog catalog) {
			final Map<String, List<?>> result = new LinkedHashMap<>();
			result.put(SchemaObjectProperties.TABLE_SPACES.getLabel(), catalog.getTableSpaces());
			result.put(SchemaObjectProperties.USERS.getLabel(), catalog.getUsers());
			result.put(SchemaObjectProperties.ROLES.getLabel(), catalog.getRoles());
			result.put(SchemaObjectProperties.ROLE_MEMBERS.getLabel(), catalog.getRoleMembers());
			result.put(SchemaObjectProperties.OBJECT_PRIVILEGES.getLabel(), catalog.getObjectPrivileges());
			result.put(SchemaObjectProperties.COLUMN_PRIVILEGES.getLabel(), catalog.getColumnPrivileges());
			result.put(SchemaObjectProperties.ROUTINE_PRIVILEGES.getLabel(), catalog.getRoutinePrivileges());
			result.put(SchemaObjectProperties.SCHEMA_PRIVILEGES.getLabel(), catalog.getSchemaPrivileges());
			result.put(SchemaObjectProperties.USER_PRIVILEGES.getLabel(), catalog.getUserPrivileges());
			result.put(SchemaObjectProperties.ROLE_PRIVILEGES.getLabel(), catalog.getRolePrivileges());
			return result;
		}

		/** Compares as the SQL generation does, so only changes that it would write count. */
		private List<String> changedServerObjects(final Catalog from, final Catalog to) {
			final DbObjectDifference difference = diff(from, to, equalsHandler());
			if (difference == null) {
				return List.of();
			}
			final Set<String> changed = difference.toDifference().getChangedProperties(dialect).keySet();
			return serverObjects(from).keySet().stream().filter(changed::contains).toList();
		}

		private EqualsHandler equalsHandler() {
			return options.equalsHandler() != null ? options.equalsHandler() : new DefaultSchemaEqualsHandler();
		}

		private Schema emptySchema(final String name) {
			final Schema schema = new Schema(name);
			if (catalogName != null) {
				final Catalog catalog = new Catalog(catalogName);
				catalog.getSchemas().add(schema);
			}
			return schema;
		}

		private static DbCommonObject<?> empty(final DbCommonObject<?> model) {
			if (model instanceof Schema schema) {
				final Schema empty = new Schema(schema.getName());
				empty.setProductName(schema.getProductName());
				empty.setProductMajorVersion(schema.getProductMajorVersion());
				empty.setProductMinorVersion(schema.getProductMinorVersion());
				return empty;
			}
			final Catalog catalog = (Catalog) model;
			final Catalog empty = new Catalog(catalog.getName());
			empty.setProductName(catalog.getProductName());
			empty.setProductMajorVersion(catalog.getProductMajorVersion());
			empty.setProductMinorVersion(catalog.getProductMinorVersion());
			for (final Schema schema : catalog.getSchemas()) {
				empty.getSchemas().add(new Schema(schema.getName()));
			}
			return empty;
		}

		private static List<Schema> schemasOf(final DbCommonObject<?> model) {
			if (model instanceof Schema schema) {
				return List.of(schema);
			}
			return new ArrayList<>(((Catalog) model).getSchemas());
		}

		private static String productName(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				return catalog.getProductName();
			}
			return ((Schema) model).getProductName();
		}

		private static Integer majorVersion(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				return catalog.getProductMajorVersion();
			}
			return ((Schema) model).getProductMajorVersion();
		}
	}
}
