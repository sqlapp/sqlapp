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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.sql.DataSource;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlRegistry;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SQL-first JDBC client: ordinary SQL with sqlapp comment templates, typed
 * result mapping, counts and streaming reads.
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcClient.builder(dataSource).build();
 * var query = jdbc.sql("""
 * 		SELECT employee_id, employee_name FROM employee
 * 		WHERE 1 = 1
 * 		/*if departmentId != null*&#47;
 * 		  AND department_id = /*departmentId*&#47;0
 * 		/*end*&#47;
 * 		ORDER BY employee_id
 * 		""").param("departmentId", departmentId).query(EmployeeSummary.class);
 * List<EmployeeSummary> employees = query.list();
 * long count = query.count();
 * }</pre>
 * <p>
 * Object writes use Schema tables and mappings registered on the builder:
 * </p>
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcClient.builder(dataSource).schema(catalog).register(Employee.class).build();
 * WriteResult<Employee> inserted = jdbc.insert(employee); // generated id written back
 * jdbc.update(employee);
 * jdbc.batchMerge(employees); // native UPSERT only
 * }</pre>
 * <p>
 * The client is immutable and thread-safe after {@link Builder#build()}.
 * Creating it performs no SQL or metadata access; the dialect is resolved from
 * driver metadata on first use unless configured explicitly. Statement
 * builders, open streams and evaluated templates are execution-local. Explicit
 * Schema objects are shared: do not modify them or their descendants after
 * build while the client is in use.
 * </p>
 */
public final class SqlappJdbcClient {

	/**
	 * Default fetch size for {@link SqlQuery#list()} and {@link SqlQuery#stream()}.
	 */
	public static final int DEFAULT_FETCH_SIZE = 500;

	/** Default number of parsed inline SQL texts kept by a client. */
	public static final int DEFAULT_SQL_TEXT_CACHE_SIZE = 10_000;

	private final ConnectionProvider connectionProvider;
	private final Dialect configuredDialect;
	private final AtomicReference<Dialect> resolvedDialect;
	private final ClassLoader resourceClassLoader;
	private final String resourceRoot;
	private final boolean cacheSqlResources;
	private final SqlRegistry includeRegistry;
	private final Converters converters;
	private final ConcurrentMap<Class<?>, ResultTypeMetadata> typeMetadata;
	private final ConcurrentMap<ResourceKey, SqlNode> resourceNodes;
	final SqlTextCache textNodes;
	private final ExceptionTranslator exceptionTranslator;
	private final SqlLog sqlLog;
	private final boolean allowNonAtomicWrites;
	private final Map<Class<?>, EntityBinding> bindings;
	private final ConcurrentMap<Class<?>, EntityBinding> bindingLookup;
	private final EntityWriter writer;
	private final EntityReader reader;
	private final AuditValues auditValues;
	private final Map<EntityBinding, List<TreePlan.Relationship>> relationships;
	private final ConcurrentMap<EntityBinding, TreePlan> treePlans;

	private record ResourceKey(String path, Class<?> dialectClass, Dialect dialect) {
	}

	/** The client of one transaction; it shares mappings and caches. */
	private SqlappJdbcClient(final SqlappJdbcClient parent, final TransactionScope scope) {
		this.connectionProvider = scope;
		this.configuredDialect = parent.configuredDialect;
		this.resolvedDialect = parent.resolvedDialect;
		this.resourceClassLoader = parent.resourceClassLoader;
		this.resourceRoot = parent.resourceRoot;
		this.cacheSqlResources = parent.cacheSqlResources;
		this.includeRegistry = parent.includeRegistry;
		this.converters = parent.converters;
		this.typeMetadata = parent.typeMetadata;
		this.resourceNodes = parent.resourceNodes;
		this.textNodes = parent.textNodes;
		this.exceptionTranslator = parent.exceptionTranslator;
		this.sqlLog = parent.sqlLog;
		this.allowNonAtomicWrites = parent.allowNonAtomicWrites;
		this.bindings = parent.bindings;
		this.bindingLookup = parent.bindingLookup;
		this.writer = parent.writer;
		this.reader = parent.reader;
		this.auditValues = parent.auditValues;
		this.relationships = parent.relationships;
		this.treePlans = parent.treePlans;
	}

	private SqlappJdbcClient(final Builder builder) {
		this.resolvedDialect = new AtomicReference<>();
		this.typeMetadata = new ConcurrentHashMap<>();
		this.resourceNodes = new ConcurrentHashMap<>();
		this.bindingLookup = new ConcurrentHashMap<>();
		this.writer = new EntityWriter(this);
		this.reader = new EntityReader(this);
		this.treePlans = new ConcurrentHashMap<>();
		this.connectionProvider = StatementTimeout.provider(builder.connectionProvider, builder.queryTimeout);
		this.configuredDialect = builder.dialect;
		this.resourceClassLoader = builder.resourceClassLoader;
		this.resourceRoot = builder.resourceRoot;
		this.cacheSqlResources = builder.cacheSqlResources;
		this.textNodes = new SqlTextCache(builder.sqlTextCacheSize);
		this.includeRegistry = builder.includeRegistry;
		final Converters resolvedConverters = builder.converters != null
				? builder.converters
				: SqlappConfig.getDefault().getConverters();
		this.converters = resolvedConverters;
		this.auditValues = new AuditValues(builder.auditClock, builder.auditActorProvider, resolvedConverters);
		this.exceptionTranslator = builder.exceptionTranslator;
		this.sqlLog = new SqlLog(builder.logParameterValues);
		this.allowNonAtomicWrites = builder.allowNonAtomicWrites;
		final List<Table> tables = !builder.schemaConfigured && !builder.mappings.isEmpty() ? withConnection(
				"schema metadata",
				lease -> EntitySchemaMetadata.read(lease.connection(), dialect(lease), builder.mappings.values()))
				: builder.tables;
		final Map<Class<?>, EntityBinding> compiled = new LinkedHashMap<>();
		for (final EntityMapping<?> mapping : builder.mappings.values()) {
			compiled.put(mapping.type(), EntityBinding.compile(mapping, tables));
		}
		this.bindings = Map.copyOf(compiled);
		final Map<EntityBinding, List<TreePlan.Relationship>> resolved = new LinkedHashMap<>();
		for (final EntityBinding parent : compiled.values()) {
			for (final EntityBinding.DeclaredChildren declaration : parent.declaredChildren()) {
				final EntityBinding child = compiled.get(declaration.childType());
				if (child == null) {
					throw new MappingException("Child type " + declaration.childType().getName() + " declared by "
							+ parent.type().getName() + " is not registered");
				}
				resolved.computeIfAbsent(parent, p -> new ArrayList<>())
						.add(TreePlan.resolve(parent, child, declaration));
			}
		}
		this.relationships = Map.copyOf(resolved);
	}

	SqlappJdbcClient scopedClient(final TransactionScope scope) {
		return new SqlappJdbcClient(this, scope);
	}

	/**
	 * A client that acquires a dedicated, owned connection from the data source for
	 * every operation or open stream.
	 */
	public static Builder builder(final DataSource dataSource) {
		return new Builder(ConnectionProvider.of(dataSource));
	}

	/**
	 * A client that borrows the caller's connection and transaction. It never
	 * commits, rolls back, closes or changes settings of the connection.
	 */
	public static Builder builder(final Connection connection) {
		return new Builder(ConnectionProvider.borrowed(connection));
	}

	/**
	 * A client using a custom connection provider, for example a framework
	 * integration.
	 */
	public static Builder builder(final ConnectionProvider connectionProvider) {
		return new Builder(Objects.requireNonNull(connectionProvider, "connectionProvider"));
	}

	/**
	 * Starts a statement from inline SQL text in sqlapp comment-template syntax.
	 */
	public SqlStatement sql(final String sql) {
		return new SqlStatement(this, SqlSource.text(sql));
	}

	/** Starts a CSV_V1 export of mapped writable columns of a registered table. */
	public FileExport exportTable(final Class<?> type) {
		return new FileExport(this, binding(type));
	}

	/** Starts an explicit, single-pass bulk input of registered Java entities. */
	public <T> BulkInput<T> bulkInto(final Class<T> type) {
		return new BulkInput<>(this, binding(type));
	}

	/**
	 * Starts a statement from a SQL resource, resolved on the client's class loader
	 * relative to its resource root. The path is used exactly; no extension or
	 * dialect variant is inferred.
	 */
	public SqlStatement sqlResource(final String resourcePath) {
		return new SqlStatement(this, SqlSource.resource(resourcePath));
	}

	/**
	 * Starts a stored procedure or function call from inline SQL text, usually in
	 * the JDBC escape syntax, with sqlapp comment templates.
	 *
	 * <pre>{@code
	 * SqlCallResult result = jdbc.call("{call add_employee(/*name*&#47;'x', /*id*&#47;0)}").param("name", "Alice")
	 * 		.outParam("id", DataType.BIGINT).execute();
	 * Long id = result.get("id", Long.class);
	 * }</pre>
	 */
	public SqlCall call(final String sql) {
		return new SqlCall(this, SqlSource.text(sql));
	}

	/**
	 * Starts a stored procedure or function call from a SQL resource; see
	 * {@link #sqlResource(String)} for the path.
	 */
	public SqlCall callResource(final String resourcePath) {
		return new SqlCall(this, SqlSource.resource(resourcePath));
	}

	/**
	 * Resolves the retrieval profile that {@link SqlQuery#stream()} would select
	 * with the default fetch size. Acquires and releases a connection; executes no
	 * SQL.
	 */
	public StreamingProfile streamingProfile() {
		return withConnection("streamingProfile", lease -> StreamingProfiles.resolve(lease.connection(),
				DEFAULT_FETCH_SIZE, StreamingMode.DEFAULT, null));
	}

	/**
	 * The configured dialect, or the dialect resolved from driver metadata. May
	 * acquire a connection on first call.
	 */
	public Dialect dialect() {
		final Dialect dialect = configuredDialect != null ? configuredDialect : resolvedDialect.get();
		if (dialect != null) {
			return dialect;
		}
		return withConnection("dialect", this::dialect);
	}

	/**
	 * Selects metadata lazily. Only a terminal get() reads the database; each get
	 * returns a fresh shared Schema-model snapshot through the dialect readers.
	 */
	public SqlMetadata metadata() {
		return new SqlMetadata(this);
	}

	// ---- transactions ----------------------------------------------------------

	/**
	 * Runs several operations in one transaction and returns the callback's value.
	 * Use the client passed to the callback: it shares the mappings and caches of
	 * this client and runs everything on one connection. Calls on this client
	 * inside the callback still use their own connection and transaction.
	 *
	 * <pre>{@code
	 * long moved = jdbc.inTransaction(tx -> {
	 * 	tx.insert(new Transfer(from, to));
	 * 	return tx.sql("UPDATE account SET owner = /*to*&#47;'' WHERE owner = /*from*&#47;''").param("to", to).param("from", from)
	 * 			.update();
	 * });
	 * }</pre>
	 * <p>
	 * A client with its own connections commits when the callback returns and rolls
	 * back when it throws; the callback's exception propagates unchanged. When a
	 * write in the callback has failed, the transaction is rolled back even if the
	 * callback catches the failure, and a {@link WriteException} is thrown. On a
	 * borrowed connection, with Spring and inside another {@code inTransaction} the
	 * callback takes part in the current transaction, which is neither committed
	 * nor rolled back here. The callback's client must not escape the callback or
	 * be used on another thread. A {@link WriteException} exposes the final
	 * transaction outcome even without a partial result. If rollback of a callback
	 * failure fails, a suppressed WriteException with reason
	 * {@code ROLLBACK_FAILED} and outcome {@code UNKNOWN} retains the rollback
	 * cause.
	 * </p>
	 */
	public <R> R inTransaction(final Function<? super SqlappJdbcClient, ? extends R> work) {
		Objects.requireNonNull(work, "work");
		return inTransaction(work, null);
	}

	/**
	 * {@link #inTransaction(Function)} with a transaction isolation level.
	 * <p>
	 * A client with its own connections sets the level before the transaction
	 * starts and restores the previous one afterwards. When the driver refuses the
	 * level or applies a weaker one, the callback does not run. A transaction that
	 * is joined, on a borrowed connection, with Spring or inside another
	 * {@code inTransaction}, keeps its level: the call fails with
	 * {@link WriteException.Reason#TRANSACTION_REQUIRED} when that level is weaker
	 * than the requested one.
	 * </p>
	 */
	public <R> R inTransaction(final IsolationLevel isolation,
			final Function<? super SqlappJdbcClient, ? extends R> work) {
		Objects.requireNonNull(isolation, "isolation");
		Objects.requireNonNull(work, "work");
		return inTransaction(work, isolation);
	}

	private <R> R inTransaction(final Function<? super SqlappJdbcClient, ? extends R> work,
			final IsolationLevel isolation) {
		return transact(true, isolation,
				(lease, scope) -> work.apply(scope == null ? this : new SqlappJdbcClient(this, scope)));
	}

	/** {@link #inTransaction(Function)} for a callback without a result. */
	public void useTransaction(final Consumer<? super SqlappJdbcClient> work) {
		Objects.requireNonNull(work, "work");
		inTransaction(tx -> {
			work.accept(tx);
			return null;
		});
	}

	/** {@link #inTransaction(IsolationLevel, Function)} without a result. */
	public void useTransaction(final IsolationLevel isolation, final Consumer<? super SqlappJdbcClient> work) {
		Objects.requireNonNull(work, "work");
		inTransaction(isolation, tx -> {
			work.accept(tx);
			return null;
		});
	}

	long update(final SqlSource source, final Map<String, Object> parameters, final Integer queryTimeout) {
		return executeSql("SQL update", source, parameters, null, (lease, evaluated) -> {
			try (PreparedStatement statement = evaluated.prepareUpdate(lease.connection(), queryTimeout)) {
				final int count = statement.executeUpdate();
				return count >= 0 ? count : largeUpdateCount(statement, count);
			}
		});
	}

	SqlUpdateResult updateAndReturnKeys(final SqlSource source, final Map<String, Object> parameters,
			final Integer timeout, final String[] columns) {
		return executeSql("SQL update with generated keys", source, parameters, null, (lease, evaluated) -> {
			try (PreparedStatement statement = evaluated.prepareKeys(lease.connection(), timeout, columns)) {
				final int count = statement.executeUpdate();
				final long affected = count >= 0 ? count : largeUpdateCount(statement, count);
				try (var keys = statement.getGeneratedKeys()) {
					return new SqlUpdateResult(affected, MapRows.read(keys,
							dialect(lease).getGeneratedKeysMetaData(keys), source.identity()));
				}
			}
		});
	}

	long[] batchUpdate(final SqlSource source, final List<Map<String, Object>> rows, final Integer timeout,
			final int batchSize) {
		return transact(false, null, (lease, scope) -> {
			final Dialect dialect = dialect(lease);
			final SqlNode node = source.isResource() ? resourceNode(source.resourcePath(), dialect)
					: textNode(source.text(), dialect);
			return SqlBatchExecutor.execute(lease.connection(), dialect, node, source.identity(), rows, timeout,
					batchSize, sqlLog, includeRegistry);
		});
	}

	SqlCallResult call(final SqlSource source, final Map<String, Object> parameters,
			final Map<String, SqlCall.Output> outputs, final List<SqlCall.Rows<?>> resultSets,
			final Integer queryTimeout, final Integer fetchSize) {
		return executeSql("SQL call", source, parameters, outputs, (lease, evaluated) -> {
			try (CallableStatement statement = evaluated.prepareCall(lease.connection(), outputs, queryTimeout,
					fetchSize)) {
				return SqlCallResult.execute(statement, evaluated.flatBinds(), outputs, resultSets, converters,
						source.identity(), fetchSize != null ? fetchSize : DEFAULT_FETCH_SIZE);
			}
		});
	}

	@FunctionalInterface
	private interface SqlWork<R> {
		R apply(ConnectionProvider.ConnectionLease lease, EvaluatedSql evaluated) throws SQLException;
	}

	/**
	 * Runs one writing SQL template in its own or in the current transaction.
	 *
	 * @param outputs declared output parameters of a call, or null for no call
	 */
	private <R> R executeSql(final String operation, final SqlSource source, final Map<String, Object> parameters,
			final Map<String, SqlCall.Output> outputs, final SqlWork<R> work) {
		final String identity = source.identity();
		return transact(false, null, (lease, scope) -> {
			final Dialect dialect = dialect(lease);
			final SqlNode node = source.isResource() ? resourceNode(source.resourcePath(), dialect)
					: textNode(source.text(), dialect);
			try (EvaluatedSql evaluated = EvaluatedSql.evaluateCall(node, parameters, outputs, identity, dialect,
					includeRegistry)) {
				evaluated.log(sqlLog);
				try {
					return work.apply(lease, evaluated);
				} catch (final SQLException e) {
					throw SqlappJdbcException.withSql(new WriteException(identity,
							operation + " failed: " + e.getMessage() + " (SQLState=" + e.getSQLState() + ", errorCode="
									+ e.getErrorCode() + ")",
							WriteException.Reason.EXECUTION_FAILED, e), evaluated.sql());
				} catch (final SqlappJdbcException e) {
					throw SqlappJdbcException.withSql(e, evaluated.sql());
				}
			} catch (final IOException e) {
				throw new SqlappJdbcException("Cannot release evaluated bind resources", identity, e);
			}
		});
	}

	/** Drivers report a count above the int range as unknown. */
	private static long largeUpdateCount(final PreparedStatement statement, final int unknown) {
		try {
			final long count = statement.getLargeUpdateCount();
			return count >= 0 ? count : unknown;
		} catch (final SQLException | RuntimeException | AbstractMethodError e) {
			return unknown;
		}
	}

	@FunctionalInterface
	private interface TransactionWork<R> {
		/** @param scope the new transaction, or null when an existing one is joined */
		R apply(ConnectionProvider.ConnectionLease lease, TransactionScope scope);
	}

	/**
	 * Runs work in a new transaction of an owned connection, or in the current
	 * transaction of a borrowed one.
	 *
	 * @param callback  whether the work is application code, whose failure is
	 *                  thrown unchanged
	 * @param isolation the required isolation level, or null for the current one
	 */
	private <R> R transact(final boolean callback, final IsolationLevel isolation,
			final TransactionWork<? extends R> work) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw exceptionTranslator.apply(e instanceof SqlappJdbcException ? (SqlappJdbcException) e
					: new WriteException("Cannot acquire a connection for writing: " + e.getMessage(),
							WriteException.Reason.TRANSACTION_REQUIRED, null, e));
		}
		final boolean owns = lease.ownsTransaction();
		final TransactionScope scope = owns ? new TransactionScope(lease.connection()) : null;
		boolean restoreAutoCommit = false;
		Integer restoreIsolation = null;
		// A failure before the transaction starts leaves nothing to roll back.
		boolean started = false;
		boolean unconfirmed = false;
		boolean working = false;
		boolean committing = false;
		Throwable failure = null;
		R value = null;
		TransactionOutcome outcome = TransactionOutcome.NOT_REQUIRED;
		boolean nonAtomic = false;
		try {
			final Connection connection = lease.connection();
			final boolean autoCommit = connection.getAutoCommit();
			started = !autoCommit;
			outcome = started ? TransactionOutcome.PENDING : TransactionOutcome.NOT_REQUIRED;
			if (autoCommit && !owns) {
				throw new WriteException(
						"Writes on a borrowed connection require auto-commit disabled so the caller controls the"
								+ " transaction; start a transaction before writing",
						WriteException.Reason.TRANSACTION_REQUIRED, null, null);
			}
			if (isolation != null) {
				final int current = connection.getTransactionIsolation();
				if (!owns) {
					if (!isolation.isSatisfiedBy(current)) {
						throw new WriteException(
								"The current transaction has isolation level " + IsolationLevel.describe(current)
										+ ", but " + isolation
										+ " was requested; the owner of the transaction must start it with that level",
								WriteException.Reason.TRANSACTION_REQUIRED, null, null);
					}
				} else if (current != isolation.jdbcValue()) {
					restoreIsolation = current;
					setIsolation(connection, isolation);
				}
			}
			if (autoCommit) {
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
				if (connection.getAutoCommit()) {
					if (callback || !allowNonAtomicWrites) {
						throw new WriteException(KEEPS_AUTO_COMMIT, WriteException.Reason.UNSUPPORTED, null, null);
					}
					restoreAutoCommit = false;
					nonAtomic = true;
				} else {
					started = true;
				}
			}
			working = true;
			outcome = nonAtomic ? TransactionOutcome.AUTO_COMMITTED : TransactionOutcome.PENDING;
			value = work.apply(lease, scope);
			working = false;
			if (owns && !nonAtomic) {
				if (scope.failure() != null) {
					throw new WriteException(
							"A write in the transaction failed, but the callback caught the failure: "
									+ (scope.failure() instanceof final SqlappJdbcException original
											? original.originalFailureMessage()
											: scope.failure().getMessage()),
							WriteException.Reason.EXECUTION_FAILED, null, scope.failure());
				}
				committing = true;
				connection.commit();
				outcome = TransactionOutcome.COMMITTED;
			}
		} catch (final SQLException | RuntimeException e) {
			if (committing) {
				unconfirmed = true;
				outcome = TransactionOutcome.UNKNOWN;
				failure = new WriteException("Commit failed; the transaction outcome is unknown: " + e.getMessage(),
						WriteException.Reason.COMMIT_FAILED, null, e);
			} else {
				failure = e instanceof SQLException
						? new WriteException("Cannot start a transaction: " + e.getMessage(),
								WriteException.Reason.EXECUTION_FAILED, null, e)
						: e;
				if (!owns && !working && e instanceof final WriteException write
						&& write.getReason() == WriteException.Reason.TRANSACTION_REQUIRED) {
					outcome = TransactionOutcome.NOT_REQUIRED;
				}
				if (owns && started) {
					outcome = rollback(lease, failure);
				}
				unconfirmed = outcome == TransactionOutcome.UNKNOWN;
			}
		} catch (final Error e) {
			failure = e;
			if (committing) {
				outcome = TransactionOutcome.UNKNOWN;
			} else if (owns && started) {
				outcome = rollback(lease, e);
			}
			unconfirmed = outcome == TransactionOutcome.UNKNOWN;
		} finally {
			if (owns) {
				scope.close();
				scope.finish(outcome);
			}
		}
		if (failure instanceof final SqlappJdbcException e) {
			final boolean localFailure = (!callback || !working) && e.bindTransaction(lease);
			if (e.belongsTo(lease) && (localFailure || e.failureOutcome() == TransactionOutcome.PENDING)) {
				e.finishTransaction(outcome);
			}
		}
		reportFailure(lease, failure, false);
		final Throwable cleanup = endLease(lease, restoreAutoCommit, restoreIsolation,
				unconfirmed || owns && scope.isSessionStateUnknown());
		if (failure != null) {
			if (callback && working && failure instanceof final RuntimeException e) {
				withCleanup(e, cleanup);
				throw e;
			}
			throw thrown(failure, cleanup);
		}
		if (cleanup != null) {
			final WriteException cleanupFailure = WriteException.withOutcome(new WriteException(
					"The transaction " + (owns ? "was committed" : "is pending")
							+ ", but cleaning up the connection failed: " + cleanup,
					WriteException.Reason.CLEANUP_FAILED, null, cleanup), outcome);
			cleanupFailure.bindTransaction(lease);
			throw exceptionTranslator.apply(cleanupFailure);
		}
		return value;
	}

	private static void setIsolation(final Connection connection, final IsolationLevel isolation) {
		final int applied;
		try {
			connection.setTransactionIsolation(isolation.jdbcValue());
			applied = connection.getTransactionIsolation();
		} catch (final SQLException e) {
			throw new WriteException("Cannot set the transaction isolation level " + isolation + ": " + e.getMessage(),
					WriteException.Reason.UNSUPPORTED, null, e);
		}
		if (!isolation.isSatisfiedBy(applied)) {
			throw new WriteException("The driver applied the transaction isolation level "
					+ IsolationLevel.describe(applied) + " instead of " + isolation, WriteException.Reason.UNSUPPORTED,
					null, null);
		}
	}

	/** Tells an enclosing {@link #inTransaction} that a write in it failed. */
	static void reportFailure(final ConnectionProvider.ConnectionLease lease, final Throwable failure,
			final boolean sessionStateUnknown) {
		if (failure instanceof final SqlappJdbcException e) {
			e.bindTransaction(lease);
		}
		if (failure != null && lease instanceof final TransactionScope scope) {
			scope.writeFailed(failure, sessionStateUnknown);
		}
	}

	// ---- file import
	// -------------------------------------------------------------

	/**
	 * Imports a CSV, TSV, XLSX, JSONL, YAML or Parquet file into the table of a
	 * registered type.
	 *
	 * <pre>{@code
	 * jdbc.importFile(Path.of("products.csv")).into(Product.class).merge();
	 * }</pre>
	 *
	 * The file is read when the import runs, not by this call.
	 */
	public FileImport importFile(final java.nio.file.Path path) {
		return new FileImport(this, path);
	}

	/**
	 * Imports multiple files in order into the table of a registered type. All
	 * files are validated together (including duplicate keys across files) and
	 * applied in one transaction.
	 *
	 * <pre>{@code
	 * jdbc.importFiles(Path.of("products_1.csv"), Path.of("products_2.csv")).into(Product.class).merge();
	 * }</pre>
	 *
	 * Files are read when the import runs, not by this call.
	 */
	public FileImport importFiles(final java.nio.file.Path... paths) {
		Objects.requireNonNull(paths, "paths");
		return importFiles(List.of(paths));
	}

	/**
	 * Imports multiple files in collection iteration order into the table of a
	 * registered type. All files are validated together (including duplicate keys
	 * across files) and applied in one transaction.
	 *
	 * Files are read when the import runs, not by this call.
	 */
	public FileImport importFiles(final Collection<java.nio.file.Path> paths) {
		return FileImport.ofFiles(this, paths);
	}

	/**
	 * Imports all files in a directory (sorted by relative path ascending) into the
	 * table of a registered type. By default only direct children are read; use
	 * {@link FileImport#recursive()} and {@link FileImport#glob(String)} to control
	 * traversal and filtering. All matched files are validated together and applied
	 * in one transaction.
	 *
	 * <pre>{@code
	 * jdbc.importDirectory(Path.of("products")).glob("*.csv").into(Product.class).merge();
	 * }</pre>
	 *
	 * The directory is scanned when the import runs, not by this call.
	 */
	public FileImport importDirectory(final java.nio.file.Path directory) {
		return FileImport.ofDirectory(this, directory);
	}

	// ---- object reads ----------------------------------------------------------

	/**
	 * Reads the row with this primary key as an entity of a registered type.
	 *
	 * <pre>{@code
	 * Optional<Employee> employee = jdbc.find(Employee.class, 1L);
	 * Optional<OrderLine> line = jdbc.find(OrderLine.class, Map.of("orderId", 1, "lineNo", 2));
	 * }</pre>
	 * <p>
	 * Every mapped column is read, also computed ones. Child collections are not
	 * loaded and, like other unmapped properties, keep their Java defaults. The row
	 * is not locked. Use {@link #sql(String)} for any other condition.
	 * </p>
	 *
	 * @param key the key value, or for a composite key a map from each key property
	 *            to its value
	 * @return the entity, or empty when no row has this key
	 * @throws MappingException         when the type is not registered, its table
	 *                                  has no primary key or the key is not mapped
	 * @throws IllegalArgumentException when the key is incomplete, null or not
	 *                                  representable in the key column
	 */
	public <T> Optional<T> find(final Class<T> type, final Object key) {
		Objects.requireNonNull(type, "type");
		final EntityBinding binding;
		final Map<String, Object> keyColumns;
		final ResultMappingPlan<T> mapper;
		try {
			binding = binding(type);
			keyColumns = EntityReader.keyColumns(binding, key);
			mapper = reader.mapper(type, binding);
		} catch (final SqlappJdbcException e) {
			throw exceptionTranslator.apply(e);
		}
		return withConnection(EntityReader.identity(binding),
				lease -> reader.find(binding, keyColumns, mapper, lease.connection(), dialect(lease)));
	}

	// ---- object writes ---------------------------------------------------------

	/**
	 * Inserts one entity. Database-generated properties must be null; their values
	 * are written back to a mutable entity and returned in the result.
	 */
	public <T> WriteResult<T> insert(final T entity) {
		return insert(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> insert(final T entity, final WriteOptions options) {
		return write(WriteOperation.INSERT, single(entity), options, null);
	}

	/** Inserts entities in JDBC batches; one transaction for the whole call. */
	public <T> WriteResult<T> batchInsert(final Collection<? extends T> entities) {
		return batchInsert(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchInsert(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.INSERT, list(entities), options, null);
	}

	/**
	 * Inserts only when the primary key or WriteOptions.matchKey is absent, using
	 * one INSERT SELECT WHERE NOT EXISTS. Existing rows are unchanged. Concurrent
	 * insert conflicts are reported, never ignored or retried. Generated values are
	 * not returned or written back; versioned entities are not supported.
	 */
	public <T> WriteResult<T> insertNotExists(final T entity) {
		return insertNotExists(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> insertNotExists(final T entity, final WriteOptions options) {
		return write(WriteOperation.INSERT_NOT_EXISTS, single(entity), options, null);
	}

	/** Batch counterpart of insertNotExists; one transaction for the whole call. */
	public <T> WriteResult<T> batchInsertNotExists(final Collection<? extends T> entities) {
		return batchInsertNotExists(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchInsertNotExists(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.INSERT_NOT_EXISTS, list(entities), options, null);
	}

	/**
	 * Writes the full state of the mapped non-key columns, nulls included, matching
	 * every primary-key column. It is not a patch: use
	 * {@link #updateColumns(Object, String...)} for partial changes, and for
	 * objects that do not hold complete state. Zero affected rows is reported, not
	 * raised.
	 */
	public <T> WriteResult<T> update(final T entity) {
		return update(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> update(final T entity, final WriteOptions options) {
		return write(WriteOperation.UPDATE, single(entity), options, null);
	}

	/** Updates only the named non-key properties, nulls included. */
	public <T> WriteResult<T> updateColumns(final T entity, final String... properties) {
		return updateColumns(entity, WriteOptions.defaults(), properties);
	}

	public <T> WriteResult<T> updateColumns(final T entity, final WriteOptions options, final String... properties) {
		Objects.requireNonNull(properties, "properties");
		return write(WriteOperation.UPDATE, single(entity), options, new LinkedHashSet<>(Arrays.asList(properties)));
	}

	/** Full-state updates in JDBC batches; one transaction for the whole call. */
	public <T> WriteResult<T> batchUpdate(final Collection<? extends T> entities) {
		return batchUpdate(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchUpdate(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.UPDATE, list(entities), options, null);
	}

	/** Deletes by every primary-key column. Zero affected rows is reported. */
	public <T> WriteResult<T> delete(final T entity) {
		return delete(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> delete(final T entity, final WriteOptions options) {
		return write(WriteOperation.DELETE, single(entity), options, null);
	}

	public <T> WriteResult<T> batchDelete(final Collection<? extends T> entities) {
		return batchDelete(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchDelete(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.DELETE, list(entities), options, null);
	}

	/**
	 * UPSERT with the dialect's native statement on the primary key or
	 * {@link WriteOptions#matchKey(String...)}. Every match-key value must be
	 * non-null. Dialects without a verified native strategy are refused; there is
	 * no SELECT-then-INSERT or UPDATE-then-INSERT fallback.
	 */
	public <T> WriteResult<T> merge(final T entity) {
		return merge(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> merge(final T entity, final WriteOptions options) {
		return write(WriteOperation.MERGE, single(entity), options, null);
	}

	/** Batch UPSERT; see {@link #merge(Object)}. */
	public <T> WriteResult<T> batchMerge(final Collection<? extends T> entities) {
		return batchMerge(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchMerge(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.MERGE, list(entities), options, null);
	}

	// ---- object trees
	// -------------------------------------------------------------

	/**
	 * Inserts a root entity and every descendant reachable through declared child
	 * collections ({@link DbChildren}), parent first. Generated parent keys
	 * propagate to the children. A null or absent child collection inserts no
	 * children; it never deletes anything.
	 */
	public TreeWriteResult insertTree(final Object root) {
		return batchInsertTree(List.of(Objects.requireNonNull(root, "root")), WriteOptions.defaults());
	}

	/** Inserts several root trees; one transaction for the whole call. */
	public TreeWriteResult batchInsertTree(final Collection<?> roots) {
		return batchInsertTree(roots, WriteOptions.defaults());
	}

	/**
	 * Inserts several root trees; {@link WriteOptions#batchSize(int)} sets how many
	 * roots are buffered and executed together.
	 */
	public TreeWriteResult batchInsertTree(final Collection<?> roots, final WriteOptions options) {
		Objects.requireNonNull(roots, "roots");
		final List<Object> list = new ArrayList<>(roots);
		if (list.isEmpty() || list.get(0) == null) {
			throw exceptionTranslator
					.apply(new TreeWriteException("No root entity", WriteException.Reason.INVALID_INPUT, null, null));
		}
		return executeTree(list.get(0).getClass(), options, session -> list.forEach(session::insertGraph));
	}

	/**
	 * Runs the callback with an entity session for the tree below the root type,
	 * then executes every registered insertion and every explicit update or delete
	 * mark in root batches and commits once (or leaves a caller/Spring transaction
	 * pending). The session can create new trees with
	 * {@link EntitySession#newEntity(java.util.function.Supplier)} or traverse
	 * selected rows with {@link EntitySession#select(Class)} and
	 * {@link EntitySession#next(Class)}; the resolved driver profile is reported in
	 * {@link TreeWriteResult#getDiagnostics()}. Traversal with MySQL Connector/J
	 * requires {@code useCursorFetch=true}.
	 *
	 * <pre>{@code
	 * jdbc.execute(Order.class, session -> {
	 * 	Order order = session.newEntity(Order::new);
	 * 	order.setCustomerId(customerId);
	 * 	OrderLine line = session.newEntity(order, OrderLine::new);
	 * 	line.setQuantity(1);
	 * });
	 * }</pre>
	 */
	public TreeWriteResult execute(final Class<?> rootType, final java.util.function.Consumer<EntitySession> work) {
		return execute(rootType, WriteOptions.defaults(), work);
	}

	public TreeWriteResult execute(final Class<?> rootType, final WriteOptions options,
			final java.util.function.Consumer<EntitySession> work) {
		Objects.requireNonNull(rootType, "rootType");
		Objects.requireNonNull(work, "work");
		return executeTree(rootType, options, work::accept);
	}

	TreePlan treePlan(final Class<?> rootType) {
		final EntityBinding root = binding(rootType);
		return treePlans.computeIfAbsent(root, r -> TreePlan.compile(r, relationships));
	}

	private TreeWriteResult executeTree(final Class<?> rootType, final WriteOptions options,
			final java.util.function.Consumer<EntitySession> work) {
		Objects.requireNonNull(options, "options");
		final TreePlan plan;
		try {
			plan = treePlan(rootType);
			if (!options.getUseDatabaseDefault().isEmpty() || !options.getDefaultWhenNull().isEmpty()
					|| options.isPreserveGeneratedValues() || options.isExpectOne() || !options.getMatchKey().isEmpty()
					|| !options.getUpdateColumns().isEmpty() || options.isReturnGeneratedValues()) {
				throw new TreeWriteException("Tree writes support only WriteOptions.batchSize",
						WriteException.Reason.INVALID_INPUT, null, null);
			}
		} catch (final RuntimeException e) {
			throw exceptionTranslator.apply(e);
		}
		final String root = plan.root().tableIdentity();
		final List<String> diagnostics = new ArrayList<>();
		diagnostics.add("Root batch size " + options.getBatchSize()
				+ " bounds buffered roots, not the descendants held in memory");
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw exceptionTranslator.apply(e instanceof SqlappJdbcException ? (SqlappJdbcException) e
					: new TreeWriteException("Cannot acquire a connection for writing: " + e.getMessage(),
							WriteException.Reason.TRANSACTION_REQUIRED, null, e));
		}
		final boolean owns = lease.ownsTransaction();
		boolean restoreAutoCommit = false;
		Throwable failure = null;
		// A failure of the application's callback propagates unchanged.
		boolean callbackFailure = false;
		EntitySession session = null;
		// Until the outcome is known, an owned connection is discarded rather than
		// restored: restoring auto-commit would commit pending work.
		boolean unconfirmed = true;
		TreeWriteResult completed = null;
		try {
			final Connection connection = lease.connection();
			if (connection.getAutoCommit()) {
				if (!owns) {
					throw new TreeWriteException(
							"Writes on a borrowed connection require auto-commit disabled so the"
									+ " caller controls the transaction",
							WriteException.Reason.TRANSACTION_REQUIRED, null, null);
				}
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
				if (connection.getAutoCommit()) {
					throw new TreeWriteException(KEEPS_AUTO_COMMIT, WriteException.Reason.UNSUPPORTED, null, null);
				}
			}
			final Map<EntityBinding.PropertyBinding, Integer> auditDigits;
			try {
				auditDigits = AuditValues.digits(plan.bindings(), dialect(lease));
			} catch (final EntityWriter.WriteFailure e) {
				throw new TreeWriteException(e.getMessage(), e.reason, null, null);
			}
			final dev.sqlapp.jdbc.sql.JdbcTreeDataSession tree = new dev.sqlapp.jdbc.sql.JdbcTreeDataSession(connection,
					plan.tables(), plan::selects, dialect(lease));
			tree.setRootBatchSize(options.getBatchSize());
			tree.setTableOperationMode(dev.sqlapp.jdbc.sql.JdbcTreeDataSession.TableOperationMode.NONE);
			final var tableOptions = tree.getTableOptions();
			tableOptions.setInsertableColumn(plan::inserts);
			tableOptions.setUpdateableColumn(plan::updates);
			tableOptions.setCreatedAtColumn(c -> false);
			tableOptions.setUpdatedAtColumn(c -> false);
			tableOptions.setOptimisticLockColumn(c -> false);
			tree.setVersionColumn(
					table -> plan.bindings().stream().filter(b -> b.table() == table && b.version() != null)
							.map(b -> b.version().column()).findFirst().orElse(null));
			final EntitySession entitySession = new EntitySession(this, plan, tree, connection, diagnostics,
					auditValues, auditDigits);
			session = entitySession;
			tree.setBeforeRootBatchHandler((batch, table, rows) -> entitySession.assignAudit());
			tree.setAfterTreeBatchHandler(rows -> entitySession.writeBack());
			final dev.sqlapp.jdbc.function.SQLConsumer<dev.sqlapp.jdbc.sql.JdbcTreeDataSession> treeWork = t -> {
				entitySession.open();
				try {
					work.accept(entitySession);
					entitySession.sealAll();
				} finally {
					entitySession.close();
				}
			};
			final dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult execution = owns ? tree.execute(treeWork)
					: tree.executeInTransaction(treeWork);
			completed = new TreeWriteResult(root, entitySession.generated(), entitySession.entityCount(),
					entitySession.rootCount(), entitySession.updateCount(), entitySession.deleteCount(), execution,
					outcome(execution.remainingTransaction()), diagnostics);
			unconfirmed = false;
		} catch (final TreeWriteException e) {
			// Raised before the tree execution starts, or by the callback; the
			// attached execution evidence, when present, tells how the transaction
			// ended.
			unconfirmed = dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure.result(e)
					.map(execution -> outcome(execution.remainingTransaction()) == TransactionOutcome.UNKNOWN)
					.orElse(false);
			failure = e;
		} catch (final SQLException | RuntimeException e) {
			final dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult execution = dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure
					.result(e).orElse(null);
			final TransactionOutcome outcome = execution != null ? outcome(execution.remainingTransaction())
					: owns ? TransactionOutcome.ROLLED_BACK : TransactionOutcome.PENDING;
			unconfirmed = outcome == TransactionOutcome.UNKNOWN;
			final boolean commitFailed = owns && execution != null && execution.failure() != null
					&& execution.failure().phase() == dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.Phase.COMMIT;
			final TreeWriteResult partial = session == null ? null
					: new TreeWriteResult(root, session.generated(), session.entityCount(), session.rootCount(),
							session.updateCount(), session.deleteCount(), execution, outcome, diagnostics);
			if (e instanceof dev.sqlapp.jdbc.sql.OptimisticLockException
					|| e.getCause() instanceof dev.sqlapp.jdbc.sql.OptimisticLockException) {
				failure = new TreeWriteException((e instanceof SQLException ? e : e.getCause()).getMessage(),
						WriteException.Reason.VERSION_CONFLICT, partial, e instanceof SQLException ? e : e.getCause());
			} else if (e instanceof EntitySession.SessionFailure sessionFailure) {
				failure = new TreeWriteException(e.getMessage(), sessionFailure.reason, partial,
						sessionFailure.getCause());
				for (final Throwable suppressed : e.getSuppressed()) {
					failure.addSuppressed(suppressed);
				}
			} else if (commitFailed) {
				failure = new TreeWriteException("Commit failed; the transaction outcome is unknown: " + e.getMessage(),
						WriteException.Reason.COMMIT_FAILED, partial, e);
			} else if (e instanceof SQLException || e instanceof SqlappJdbcException) {
				failure = new TreeWriteException("Tree execution failed: " + e.getMessage(),
						e instanceof MappingException ? WriteException.Reason.INVALID_INPUT
								: WriteException.Reason.EXECUTION_FAILED,
						partial, e);
			} else {
				// The tree execution evidence is attached as a suppressed exception.
				failure = e;
				callbackFailure = true;
			}
		} catch (final Error e) {
			unconfirmed = dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure.result(e)
					.map(execution -> outcome(execution.remainingTransaction()) == TransactionOutcome.UNKNOWN)
					.orElse(true);
			failure = e;
		}
		reportFailure(lease, failure, false);
		final Throwable cleanup = endLease(lease, restoreAutoCommit, unconfirmed);
		if (failure != null) {
			throw callbackFailure ? (RuntimeException) withCleanup(failure, cleanup) : thrown(failure, cleanup);
		}
		if (cleanup != null) {
			final TreeWriteException cleanupFailure = new TreeWriteException(
					"The tree write completed with transaction" + " outcome " + completed.getTransactionOutcome()
							+ ", but cleaning up the connection failed: " + cleanup,
					WriteException.Reason.CLEANUP_FAILED, completed, cleanup);
			cleanupFailure.bindTransaction(lease);
			throw exceptionTranslator.apply(cleanupFailure);
		}
		return completed;
	}

	private static Throwable withCleanup(final Throwable failure, final Throwable cleanup) {
		if (cleanup != null && cleanup != failure) {
			failure.addSuppressed(cleanup);
		}
		return failure;
	}

	/**
	 * The exception to throw for a failure. The cleanup failure is attached before
	 * the translation, which may replace the exception. An Error is thrown as is.
	 */
	RuntimeException thrown(final Throwable failure, final Throwable cleanup) {
		withCleanup(failure, cleanup);
		if (failure instanceof final Error error) {
			throw error;
		}
		return exceptionTranslator.apply((RuntimeException) failure);
	}

	private static TransactionOutcome outcome(
			final dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome outcome) {
		return switch (outcome) {
		case NOT_REQUIRED -> TransactionOutcome.NOT_REQUIRED;
		case COMMITTED -> TransactionOutcome.COMMITTED;
		case ROLLED_BACK -> TransactionOutcome.ROLLED_BACK;
		case PENDING -> TransactionOutcome.PENDING;
		case UNKNOWN -> TransactionOutcome.UNKNOWN;
		};
	}

	private static <T> List<T> single(final T entity) {
		Objects.requireNonNull(entity, "entity");
		return List.of(entity);
	}

	private static <T> List<T> list(final Collection<? extends T> entities) {
		Objects.requireNonNull(entities, "entities");
		return new ArrayList<>(entities);
	}

	private <T> WriteResult<T> write(final WriteOperation operation, final List<T> inputs, final WriteOptions options,
			final Set<String> updateProperties) {
		Objects.requireNonNull(options, "options");
		final EntityBinding binding;
		final EntityWriter.Run<T> run;
		try {
			if (inputs.isEmpty()) {
				throw new WriteException("No inputs", WriteException.Reason.INVALID_INPUT, null, null);
			}
			if (inputs.get(0) == null) {
				throw new WriteException("Input 0 is null", WriteException.Reason.INVALID_INPUT, null, null);
			}
			binding = binding(inputs.get(0).getClass());
			run = new EntityWriter.Run<>(operation, binding);
			try {
				EntityWriter.requireSameBinding(inputs, binding, this::binding);
				EntityWriter.validateOptions(binding, operation, options, updateProperties);
			} catch (final EntityWriter.WriteFailure e) {
				throw new WriteException(e.getMessage(), e.reason, run.result(null), e.getCause());
			}
		} catch (final RuntimeException e) {
			throw exceptionTranslator.apply(e);
		}
		final String identity = operation.name().toLowerCase(java.util.Locale.ROOT) + ":" + binding.tableIdentity();
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw exceptionTranslator.apply(e instanceof SqlappJdbcException ? (SqlappJdbcException) e
					: new WriteException("Cannot acquire a connection for writing: " + e.getMessage(),
							WriteException.Reason.TRANSACTION_REQUIRED, run.result(null), e));
		}
		final boolean owns = lease.ownsTransaction();
		boolean restoreAutoCommit = false;
		boolean unconfirmed = false;
		boolean committing = false;
		// False while nothing that a rollback must end has started.
		boolean transactional = true;
		boolean nonAtomic = false;
		boolean executed = false;
		Throwable failure = null;
		WriteResult<T> completed = null;
		try {
			final Connection connection = lease.connection();
			if (connection.getAutoCommit()) {
				if (!owns) {
					throw new EntityWriter.WriteFailure(WriteException.Reason.TRANSACTION_REQUIRED,
							"Writes on a borrowed connection require auto-commit disabled so the caller controls the"
									+ " transaction; start a transaction before writing",
							null);
				}
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
				if (connection.getAutoCommit()) {
					transactional = false;
					if (!allowNonAtomicWrites) {
						throw new EntityWriter.WriteFailure(WriteException.Reason.UNSUPPORTED, KEEPS_AUTO_COMMIT, null);
					}
					restoreAutoCommit = false;
					nonAtomic = true;
				}
			}
			// Inside the transaction, on the calling thread, before any SQL.
			final AuditValues.Capture audit = auditValues.capture(binding, operation, inputs);
			executed = true;
			writer.execute(run, connection, dialect(lease), inputs, options, updateProperties, audit,
					owns || lease instanceof TransactionScope);
			if (owns && !nonAtomic) {
				committing = true;
				connection.commit();
			}
			completed = run.result(nonAtomic ? TransactionOutcome.AUTO_COMMITTED
					: owns ? TransactionOutcome.COMMITTED : TransactionOutcome.PENDING);
		} catch (final SQLException | RuntimeException e) {
			if (committing) {
				unconfirmed = true;
				failure = new WriteException("Commit failed; the transaction outcome is unknown: " + e.getMessage(),
						WriteException.Reason.COMMIT_FAILED, run.result(TransactionOutcome.UNKNOWN), e);
			} else {
				final EntityWriter.WriteFailure writeFailure = e instanceof final EntityWriter.WriteFailure f ? f
						: null;
				final WriteException.Reason reason = writeFailure != null ? writeFailure.reason
						: e instanceof MappingException ? WriteException.Reason.INVALID_INPUT
								: WriteException.Reason.EXECUTION_FAILED;
				final TransactionOutcome outcome = owns
						? transactional ? rollback(lease, e)
								: nonAtomic && executed ? TransactionOutcome.AUTO_COMMITTED
										: TransactionOutcome.NOT_REQUIRED
						: reason == WriteException.Reason.TRANSACTION_REQUIRED ? TransactionOutcome.NOT_REQUIRED
								: TransactionOutcome.PENDING;
				// An unrestored session setting makes the connection unsafe to reuse.
				unconfirmed = outcome == TransactionOutcome.UNKNOWN || run.sessionStateUnknown;
				failure = new WriteException((writeFailure != null ? e.getMessage() : String.valueOf(e)), reason,
						run.result(outcome), writeFailure != null ? e.getCause() : e);
				SqlappJdbcException.withSql(failure, run.failedSql);
				if (writeFailure != null) {
					for (final Throwable suppressed : e.getSuppressed()) {
						failure.addSuppressed(suppressed);
					}
				}
			}
		} catch (final Error e) {
			failure = e;
			unconfirmed = committing || owns && transactional && rollback(lease, e) == TransactionOutcome.UNKNOWN
					|| run.sessionStateUnknown;
		}
		if (completed != null) {
			try {
				run.writeBack();
			} catch (final RuntimeException e) {
				failure = new WriteException(
						"The write completed, but a new version or audit value could not be set on its input: "
								+ e.getMessage(),
						WriteException.Reason.GENERATED_VALUES, completed, e);
			}
		}
		reportFailure(lease, failure, run.sessionStateUnknown);
		final Throwable cleanup = endLease(lease, restoreAutoCommit, unconfirmed);
		if (failure != null) {
			throw thrown(failure, cleanup);
		}
		if (cleanup != null) {
			final WriteException cleanupFailure = new WriteException(
					"The write completed with transaction outcome " + completed.getTransactionOutcome()
							+ ", but cleaning up the connection failed: " + cleanup,
					WriteException.Reason.CLEANUP_FAILED, completed, cleanup);
			cleanupFailure.bindTransaction(lease);
			throw exceptionTranslator.apply(cleanupFailure);
		}
		return completed;
	}

	/**
	 * Ends a lease after a write. An owned connection whose transaction end is
	 * unconfirmed is discarded without restoring auto-commit, which would commit
	 * pending work; otherwise auto-commit is restored when the client changed it
	 * and the lease is released, or discarded when that fails. Returns the first
	 * cleanup failure, or null.
	 */
	static Throwable endLease(final ConnectionProvider.ConnectionLease lease, final boolean restoreAutoCommit,
			final boolean unconfirmed) {
		return endLease(lease, restoreAutoCommit, null, unconfirmed);
	}

	/** @param restoreIsolation the JDBC isolation level to restore, or null */
	private static Throwable endLease(final ConnectionProvider.ConnectionLease lease, final boolean restoreAutoCommit,
			final Integer restoreIsolation, final boolean unconfirmed) {
		if (lease.ownsTransaction() && unconfirmed) {
			try {
				lease.discard();
				return null;
			} catch (final SQLException | RuntimeException e) {
				return e;
			}
		}
		Throwable failure = null;
		if (restoreAutoCommit) {
			try {
				lease.connection().setAutoCommit(true);
			} catch (final SQLException | RuntimeException e) {
				failure = e;
			}
		}
		if (restoreIsolation != null && failure == null) {
			try {
				lease.connection().setTransactionIsolation(restoreIsolation);
			} catch (final SQLException | RuntimeException e) {
				failure = e;
			}
		}
		try {
			if (failure == null) {
				lease.release();
			} else {
				// A pool must not hand out a connection with changed settings.
				lease.discard();
			}
		} catch (final SQLException | RuntimeException e) {
			if (failure == null) {
				failure = e;
			} else {
				failure.addSuppressed(e);
			}
		}
		return failure;
	}

	/**
	 * Some drivers, such as the Databricks driver, ignore setAutoCommit(false):
	 * every statement then commits on its own, a failed write could not be undone
	 * and no transaction outcome would be true.
	 */
	static final String KEEPS_AUTO_COMMIT = "The connection keeps auto-commit enabled after setAutoCommit(false),"
			+ " so every statement would commit on its own and a failed write could not be undone; writes are"
			+ " refused on this database (set Builder.allowNonAtomicWrites(true) to allow non-atomic entity and SQL"
			+ " writes)";

	static TransactionOutcome rollback(final ConnectionProvider.ConnectionLease lease, final Throwable failure) {
		try {
			lease.connection().rollback();
			return TransactionOutcome.ROLLED_BACK;
		} catch (final SQLException | RuntimeException e) {
			failure.addSuppressed(
					WriteException.withOutcome(new WriteException("Rollback failed; the transaction outcome is unknown",
							WriteException.Reason.ROLLBACK_FAILED, null, e), TransactionOutcome.UNKNOWN));
			return TransactionOutcome.UNKNOWN;
		}
	}

	EntityBinding binding(final Class<?> type) {
		final EntityBinding binding = registeredBinding(type);
		if (binding == null) {
			throw new MappingException("No persistence mapping is registered for " + type.getName()
					+ "; call Builder.register(" + type.getSimpleName() + ".class) with its Schema table");
		}
		return binding;
	}

	/** The mapping of the type or its nearest registered superclass, or null. */
	private EntityBinding registeredBinding(final Class<?> type) {
		final EntityBinding cached = bindingLookup.get(type);
		if (cached != null) {
			return cached;
		}
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			final EntityBinding binding = bindings.get(c);
			if (binding != null) {
				bindingLookup.putIfAbsent(type, binding);
				return binding;
			}
		}
		return null;
	}

	// ---- internal ------------------------------------------------------------

	ExceptionTranslator exceptionTranslator() {
		return exceptionTranslator;
	}

	SqlLog sqlLog() {
		return sqlLog;
	}

	ConnectionProvider connectionProvider() {
		return connectionProvider;
	}

	Converters converters() {
		return converters;
	}

	Dialect dialect(final ConnectionProvider.ConnectionLease lease) {
		if (configuredDialect != null) {
			return configuredDialect;
		}
		Dialect dialect = resolvedDialect.get();
		if (dialect == null) {
			dialect = DialectResolver.getInstance().getDialect(lease.connection());
			if (dialect == null) {
				throw new SqlappJdbcException("Cannot resolve a sqlapp dialect for the connection;"
						+ " add the dialect module to the class path or configure Builder.dialect(...)");
			}
			resolvedDialect.set(dialect);
		}
		return dialect;
	}

	ResultTypeMetadata metadata(final Class<?> type) {
		return typeMetadata.computeIfAbsent(type, t -> ResultTypeMetadata.of(t, registeredBinding(t)));
	}

	SqlEvaluationOptions evaluationOptions(final Dialect dialect) {
		return SqlEvaluationOptions.of(dialect, includeRegistry);
	}

	SqlNode parse(final String text, final Dialect dialect, final String sourceIdentity) {
		try {
			return SqlParser.getInstance().parse(dialect, text);
		} catch (final RuntimeException e) {
			throw new SqlTemplateException("Cannot parse the SQL template: " + e.getMessage(), sourceIdentity, e);
		}
	}

	/** The parsed template of inline SQL text, shared by all statements. */
	SqlNode textNode(final String text, final Dialect dialect) {
		return textNodes.get(text, dialect, () -> parse(text, dialect, SqlSource.text(text).identity()));
	}

	SqlNode resourceNode(final String path, final Dialect dialect) {
		if (!cacheSqlResources) {
			return parse(loadResource(path), dialect, "resource:" + path);
		}
		return resourceNodes.computeIfAbsent(new ResourceKey(path, dialect.getClass(), dialect),
				key -> parse(loadResource(path), dialect, "resource:" + path));
	}

	private String loadResource(final String path) {
		final String fullPath = resourceRoot + (path.startsWith("/") ? path.substring(1) : path);
		try (InputStream input = resourceClassLoader.getResourceAsStream(fullPath)) {
			if (input == null) {
				throw new SqlTemplateException("SQL resource not found on the class path: " + fullPath,
						"resource:" + path, (Throwable) null);
			}
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new SqlTemplateException("Cannot read SQL resource " + fullPath, "resource:" + path, e);
		}
	}

	@FunctionalInterface
	interface LeaseCallback<R> {
		R apply(ConnectionProvider.ConnectionLease lease) throws SQLException;
	}

	/**
	 * Runs a non-streaming read on one lease and releases it, preserving the
	 * primary failure. Nothing is committed on an owned connection without
	 * auto-commit.
	 */
	<R> R withConnection(final String sourceIdentity, final LeaseCallback<R> callback) {
		return withConnection(sourceIdentity, false, callback);
	}

	/** @param forWrite whether the requirements of a write must be met */
	<R> R withConnection(final String sourceIdentity, final boolean forWrite, final LeaseCallback<R> callback) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = forWrite ? connectionProvider.acquireForWrite() : connectionProvider.acquire();
		} catch (final SQLException e) {
			throw exceptionTranslator.apply(translate("Cannot acquire a connection", e, sourceIdentity));
		}
		R result = null;
		Throwable failure = null;
		try {
			result = callback.apply(lease);
		} catch (final Error e) {
			failure = e;
		} catch (final SQLException | RuntimeException e) {
			failure = translate("JDBC operation failed", e, sourceIdentity);
		}
		Throwable cleanup = endRead(lease);
		if (failure == null && cleanup != null) {
			failure = translate("Cannot release the connection", cleanup, sourceIdentity);
			cleanup = null;
		}
		if (failure != null) {
			throw thrown(failure, cleanup);
		}
		return result;
	}

	/**
	 * Ends a lease after a read. An owned connection that came without auto-commit
	 * is rolled back first, like the read scope of a stream, or discarded when its
	 * transaction cannot be ended. Returns the first cleanup failure, or null.
	 */
	private static Throwable endRead(final ConnectionProvider.ConnectionLease lease) {
		Throwable failure = null;
		if (lease.ownsTransaction()) {
			try {
				final Connection connection = lease.connection();
				if (!connection.getAutoCommit()) {
					connection.rollback();
				}
			} catch (final SQLException | RuntimeException e) {
				failure = e;
			}
		}
		try {
			if (failure == null) {
				lease.release();
			} else {
				lease.discard();
			}
		} catch (final SQLException | RuntimeException e) {
			if (failure == null) {
				failure = e;
			} else {
				failure.addSuppressed(e);
			}
		}
		return failure;
	}

	static RuntimeException translate(final String message, final Throwable failure, final String sourceIdentity) {
		if (failure instanceof SqlappJdbcException) {
			return (SqlappJdbcException) failure;
		}
		if (failure instanceof Error) {
			throw (Error) failure;
		}
		if (failure instanceof SQLException) {
			final SQLException sqlException = (SQLException) failure;
			return new SqlappJdbcException(message + ": " + sqlException.getMessage() + " (SQLState="
					+ sqlException.getSQLState() + ", errorCode=" + sqlException.getErrorCode() + ")", sourceIdentity,
					sqlException);
		}
		if (failure instanceof RuntimeException) {
			return (RuntimeException) failure;
		}
		return new SqlappJdbcException(message + ": " + failure, sourceIdentity, failure);
	}

	/**
	 * Builder of {@link SqlappJdbcClient}.
	 */
	public static final class Builder {
		private final ConnectionProvider connectionProvider;
		private Integer queryTimeout;
		private Dialect dialect;
		private ClassLoader resourceClassLoader = defaultClassLoader();
		private String resourceRoot = "";
		private boolean cacheSqlResources = true;
		private int sqlTextCacheSize = DEFAULT_SQL_TEXT_CACHE_SIZE;
		private SqlRegistry includeRegistry;
		private Converters converters = null;
		private ExceptionTranslator exceptionTranslator = ExceptionTranslator.NONE;
		private java.time.Clock auditClock = java.time.Clock.systemDefaultZone();
		private java.util.function.Supplier<?> auditActorProvider;
		private boolean logParameterValues;
		private boolean allowNonAtomicWrites;
		private boolean schemaConfigured;
		private final List<Table> tables = new ArrayList<>();
		private final Map<Class<?>, EntityMapping<?>> mappings = new LinkedHashMap<>();

		private Builder(final ConnectionProvider connectionProvider) {
			this.connectionProvider = connectionProvider;
		}

		/**
		 * JDBC timeout in seconds for every statement, including entity, tree and
		 * import operations. Zero means no client limit. A statement's own timeout and
		 * an external transaction deadline can shorten this limit.
		 */
		public Builder queryTimeout(final int seconds) {
			if (seconds < 0) {
				throw new IllegalArgumentException("queryTimeout must not be negative");
			}
			this.queryTimeout = seconds;
			return this;
		}

		private static ClassLoader defaultClassLoader() {
			final ClassLoader loader = Thread.currentThread().getContextClassLoader();
			return loader != null ? loader : SqlappJdbcClient.class.getClassLoader();
		}

		/**
		 * Uses this dialect instead of resolving it from driver metadata.
		 */
		public Builder dialect(final Dialect dialect) {
			this.dialect = Objects.requireNonNull(dialect, "dialect");
			return this;
		}

		/** Class loader used for {@link SqlappJdbcClient#sqlResource(String)}. */
		public Builder resourceClassLoader(final ClassLoader classLoader) {
			this.resourceClassLoader = Objects.requireNonNull(classLoader, "classLoader");
			return this;
		}

		/**
		 * Class path prefix prepended to resource paths, for example {@code sql/}.
		 */
		public Builder resourceRoot(final String resourceRoot) {
			Objects.requireNonNull(resourceRoot, "resourceRoot");
			String root = resourceRoot.startsWith("/") ? resourceRoot.substring(1) : resourceRoot;
			if (!root.isEmpty() && !root.endsWith("/")) {
				root = root + "/";
			}
			this.resourceRoot = root;
			return this;
		}

		/**
		 * Whether parsed SQL resources are cached per dialect in this client. Enabled
		 * by default; disable during development to pick up edits.
		 */
		public Builder cacheSqlResources(final boolean cacheSqlResources) {
			this.cacheSqlResources = cacheSqlResources;
			return this;
		}

		/**
		 * Maximum number of parsed inline SQL texts kept by this client; the least
		 * recently used one is dropped first. The default is
		 * {@value SqlappJdbcClient#DEFAULT_SQL_TEXT_CACHE_SIZE}; 0 disables the cache.
		 * Pass varying values with {@code param(...)} instead of concatenating them, so
		 * that the text stays the same.
		 */
		public Builder sqlTextCacheSize(final int size) {
			if (size < 0) {
				throw new IllegalArgumentException("sqlTextCacheSize must not be negative: " + size);
			}
			this.sqlTextCacheSize = size;
			return this;
		}

		/** Registry that resolves {@code include} directives in templates. */
		public Builder includeRegistry(final SqlRegistry registry) {
			this.includeRegistry = Objects.requireNonNull(registry, "registry");
			return this;
		}

		/** Value converters used for result mapping. */
		public Builder converters(final Converters converters) {
			this.converters = Objects.requireNonNull(converters, "converters");
			return this;
		}

		/**
		 * Clock of the times that the client sets in audit properties such as
		 * {@link DbCreatedAt}; its zone gives {@code LocalDateTime} and
		 * {@code OffsetDateTime} values. The default,
		 * {@code Clock.systemDefaultZone()}, uses the JVM default zone when the client
		 * is built, so local times can differ between hosts: configure the clock when
		 * they must not. A write call, or a tree root batch, takes one time for all its
		 * entities.
		 */
		public Builder auditClock(final java.time.Clock clock) {
			this.auditClock = Objects.requireNonNull(clock, "clock");
			return this;
		}

		/**
		 * Supplies the actor that the client sets in {@link DbCreatedBy} and
		 * {@link DbUpdatedBy} properties, converted to the property type. It is called
		 * once per write call or tree root batch, on the calling thread inside the
		 * write's transaction, and only when an entity needs the actor. A write that
		 * needs an actor fails before it executes SQL when no provider is configured,
		 * it returns null or the value cannot be converted.
		 */
		public Builder auditActorProvider(final java.util.function.Supplier<?> provider) {
			this.auditActorProvider = Objects.requireNonNull(provider, "provider");
			return this;
		}

		/**
		 * Translates failures before they are thrown, for example into Spring's
		 * DataAccessException hierarchy.
		 */
		public Builder exceptionTranslator(final ExceptionTranslator translator) {
			this.exceptionTranslator = Objects.requireNonNull(translator, "translator");
			return this;
		}

		/**
		 * Whether the SQL log also has the bind values. The client logs the SQL of
		 * queries, updates, calls and object writes at DEBUG with the logger named like
		 * {@link SqlappJdbcClient}. Values can be passwords or personal data, so they
		 * are logged only with {@code true}; the default is {@code false}.
		 */
		public Builder logParameterValues(final boolean logParameterValues) {
			this.logParameterValues = logParameterValues;
			return this;
		}

		/**
		 * Explicitly allows entity writes and standalone SQL updates to proceed when
		 * the JDBC driver ignores {@code setAutoCommit(false)} (for example
		 * Databricks). Every statement then commits on its own and reports
		 * {@link TransactionOutcome#AUTO_COMMITTED} without commit or rollback.
		 * {@link SqlappJdbcClient#inTransaction}, {@link SqlappJdbcClient#useTransaction}
		 * and multi-table tree writes remain refused. Defaults to {@code false}.
		 */
		public Builder allowNonAtomicWrites(final boolean allowNonAtomicWrites) {
			this.allowNonAtomicWrites = allowNonAtomicWrites;
			return this;
		}

		/**
		 * Supplies authoritative tables for object mappings and disables automatic
		 * metadata discovery, also for an empty catalog. No database is accessed to
		 * build a client with an explicit Schema. Schema objects are not copied; do not
		 * modify them or their descendants after build while the client is in use. This
		 * applies to every schema overload.
		 */
		public Builder schema(final Catalog catalog) {
			Objects.requireNonNull(catalog, "catalog");
			schemaConfigured = true;
			catalog.getSchemas().forEach(this::schema);
			return this;
		}

		/**
		 * Supplies authoritative schemas, including a collection read by
		 * metadata().schemas().get().
		 */
		public Builder schema(final SchemaCollection schemas) {
			Objects.requireNonNull(schemas, "schemas");
			schemaConfigured = true;
			schemas.forEach(this::schema);
			return this;
		}

		/** Registers the tables of a schema for object mappings. */
		public Builder schema(final Schema schema) {
			Objects.requireNonNull(schema, "schema");
			schemaConfigured = true;
			schema.getTables().forEach(this::table);
			return this;
		}

		/** Registers tables for object mappings. */
		public Builder schema(final Table... tables) {
			Objects.requireNonNull(tables, "tables");
			schemaConfigured = true;
			for (final Table table : tables) {
				table(table);
			}
			return this;
		}

		private void table(final Table table) {
			Objects.requireNonNull(table, "table");
			if (!tables.contains(table)) {
				tables.add(table);
			}
		}

		/**
		 * Registers entity types mapped by convention and annotations. Mappings are
		 * compiled and validated by {@link #build()}.
		 */
		public Builder register(final Class<?>... types) {
			Objects.requireNonNull(types, "types");
			for (final Class<?> type : types) {
				register(EntityMapping.of(type));
			}
			return this;
		}

		/** Registers a programmatic mapping, replacing one of the same type. */
		public Builder register(final EntityMapping<?> mapping) {
			Objects.requireNonNull(mapping, "mapping");
			mappings.put(mapping.type(), mapping);
			return this;
		}

		/**
		 * Builds the client and validates registered entity mappings. Without an
		 * explicit schema(...), reads their table metadata once through an acquired
		 * read connection using the resolved dialect. An explicit Schema is
		 * authoritative and disables discovery. With no entities no connection is
		 * opened. No DDL or DML is executed. Rebuild the client after schema changes.
		 * Supplied Schema objects are shared, not copied: do not modify them or their
		 * descendants after build while this client is in use.
		 *
		 * @throws MappingException when a mapping does not resolve unambiguously
		 */
		public SqlappJdbcClient build() {
			return new SqlappJdbcClient(this);
		}
	}
}
