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

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.AbstractMergeTableFactory;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.client.EntityBinding.PropertyBinding;
import dev.sqlapp.jdbc.sql.JdbcHandlerUtils;
import dev.sqlapp.jdbc.sql.SequenceGenerator;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * Executes object writes with the dialect's Schema-based SQL factories on one
 * connection. Transaction ownership is handled by the client.
 */
final class EntityWriter {

	/** Internal failure; the client converts it to {@link WriteException}. */
	static final class WriteFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;
		final WriteException.Reason reason;

		WriteFailure(final WriteException.Reason reason, final String message, final Throwable cause) {
			super(message, cause);
			this.reason = reason;
		}
	}

	private record PlanKey(EntityBinding binding, WriteOperation operation, List<String> columns, String key,
			Dialect dialect, Set<String> updateColumns, boolean returningResultSet) {
	}

	/** SQL of one operation and column shape. */
	private record Plan(Table projection, SqlNode node, List<PropertyBinding> written,
			List<PropertyBinding> generatedToRead, IdentityInsert identityInsert, boolean returningResultSet,
			String targetTableAlias) {

		/** Whether an input of the same run and this shape can use the plan. */
		boolean matches(final Shape shape) {
			return written.equals(shape.written()) && generatedToRead.equals(shape.generatedToRead());
		}
	}

	/**
	 * Session statements around explicit identity values, for dialects that need
	 * them (SQL Server).
	 */
	private record IdentityInsert(String on, String off) {
	}

	/** Resolved, validated request: what every input writes. */
	private record Shape(List<PropertyBinding> written, List<PropertyBinding> generatedToRead,
			List<PropertyBinding> sequenceAllocated) {
	}

	private record SequenceKey(EntityBinding binding, String column, Dialect dialect) {
	}

	/** A sequence and the SQL that allocates its next values. */
	private record SequencePlan(Sequence sequence, SqlNode nextValues) {
	}

	private final ConcurrentMap<PlanKey, Plan> plans = new ConcurrentHashMap<>();
	/** Empty for a sequence whose values the dialect cannot allocate in advance. */
	private final ConcurrentMap<SequenceKey, Optional<SequencePlan>> sequencePlans = new ConcurrentHashMap<>();
	private final SqlappJdbcClient client;

	EntityWriter(final SqlappJdbcClient client) {
		this.client = client;
	}

	/** Mutable evidence of one run, turned into a result by the client. */
	static final class Run<T> {
		final WriteOperation operation;
		final EntityBinding binding;
		final List<Object> results = new ArrayList<>();
		final List<WriteResult.Entry<T>> entries = new ArrayList<>();
		final List<String> diagnostics = new ArrayList<>();
		final Set<WriteStrategy> strategies = new HashSet<>();
		List<String> matchKey = List.of();
		NativeUpsertStrategy upsert;
		String dialect;
		int executions;
		int inputCount;
		/** A session setting changed by the client could not be restored. */
		boolean sessionStateUnknown;
		/** The SQL of the first failed statement, or null. */
		String failedSql;
		private final List<PropertyUpdate> writeBacks = new ArrayList<>();
		/** The input's audit values were not reported because its count is unknown. */
		boolean auditCountUnknown;

		/**
		 * Sets the new versions and the audit values on mutable inputs. They are set
		 * only after the whole write succeeded, so that a failed one leaves the values
		 * that were read.
		 */
		void writeBack() {
			writeBacks.forEach(v -> v.property().set(v.input(), v.value()));
		}

		/** Names the write in the SQL log. */
		String identity() {
			return operation.name().toLowerCase(java.util.Locale.ROOT) + ":" + binding.tableIdentity();
		}

		Run(final WriteOperation operation, final EntityBinding binding) {
			this.operation = operation;
			this.binding = binding;
		}

		WriteResult<T> result(final TransactionOutcome outcome) {
			return new WriteResult<>(operation, binding.tableIdentity(), dialect, strategy(), upsert, matchKey, entries,
					executions, diagnostics, outcome);
		}

		private WriteStrategy strategy() {
			if (strategies.contains(WriteStrategy.PER_ROW_GENERATED_KEYS)) {
				return WriteStrategy.PER_ROW_GENERATED_KEYS;
			}
			if (strategies.contains(WriteStrategy.JDBC_BATCH_WITH_GENERATED_KEYS)) {
				return WriteStrategy.JDBC_BATCH_WITH_GENERATED_KEYS;
			}
			if (strategies.contains(WriteStrategy.DYNAMIC_SHAPE_BATCH)) {
				return WriteStrategy.DYNAMIC_SHAPE_BATCH;
			}
			if (strategies.contains(WriteStrategy.JDBC_BATCH)) {
				return WriteStrategy.JDBC_BATCH;
			}
			return strategies.isEmpty() ? null : WriteStrategy.SINGLE_STATEMENT;
		}
	}

	/** A version or audit value to set on an input once the write has succeeded. */
	private record PropertyUpdate(PropertyBinding property, Object input, Object value) {
	}

	private static WriteFailure invalid(final String message) {
		return new WriteFailure(WriteException.Reason.INVALID_INPUT, message, null);
	}

	private static WriteFailure unsupported(final String message) {
		return new WriteFailure(WriteException.Reason.UNSUPPORTED, message, null);
	}

	// ---- validation independent of the dialect --------------------------------

	static void validateOptions(final EntityBinding binding, final WriteOperation operation, final WriteOptions options,
			final Set<String> updateProperties) {
		validateAudit(binding, operation, options, updateProperties);
		if (!options.getUpdateColumns().isEmpty()) {
			if (operation != WriteOperation.MERGE) {
				throw invalid(
						"WriteOptions.updateColumns applies to merge and batchMerge only; use updateColumns(entity, ...) for updates");
			}
			for (final String name : options.getUpdateColumns()) {
				final PropertyBinding property = requireProperty(binding, name, "updateColumns");
				if (property.key() || property.version() || property.generated() || !property.writable()
						|| options.getMatchKey().contains(name)) {
					throw invalid("updateColumns cannot change key, version, generated or computed property " + name);
				}
			}
		}
		for (final String property : options.getUseDatabaseDefault()) {
			requireProperty(binding, property, "useDatabaseDefault");
		}
		for (final String property : options.getDefaultWhenNull()) {
			requireProperty(binding, property, "defaultWhenNull");
		}
		for (final String property : options.getMatchKey()) {
			requireProperty(binding, property, "matchKey");
		}
		if (binding.version() != null && (options.getUseDatabaseDefault().contains(binding.version().name())
				|| options.getDefaultWhenNull().contains(binding.version().name()))) {
			throw invalid("Version property " + binding.version().name()
					+ " is always inserted; leave it null to start at 0");
		}
		if (operation != WriteOperation.INSERT && operation != WriteOperation.INSERT_NOT_EXISTS
				&& (!options.getUseDatabaseDefault().isEmpty() || !options.getDefaultWhenNull().isEmpty()
						|| options.isPreserveGeneratedValues())) {
			throw invalid(
					"useDatabaseDefault, defaultWhenNull and preserveGeneratedValues apply to insert operations only");
		}
		if (operation != WriteOperation.MERGE && operation != WriteOperation.INSERT_NOT_EXISTS
				&& !options.getMatchKey().isEmpty()) {
			throw invalid("matchKey applies to merge and insertNotExists only");
		}
		if (operation != WriteOperation.MERGE && options.isReturnGeneratedValues()) {
			throw invalid("returnGeneratedValues applies to merge and batchMerge only");
		}
		if (updateProperties != null) {
			if (updateProperties.isEmpty()) {
				throw invalid("updateColumns requires at least one property");
			}
			for (final String property : updateProperties) {
				final PropertyBinding binding2 = requireProperty(binding, property, "updateColumns");
				if (binding2.version()) {
					throw invalid("updateColumns checks and increments version property " + property
							+ " by itself; do not name it");
				}
				if (binding2.key()) {
					throw invalid("updateColumns cannot change primary-key property " + property);
				}
				if (!binding2.writable() || binding2.generated()) {
					throw invalid("Property " + property + " maps a generated or computed column and is not updated");
				}
			}
		}
	}

	/**
	 * The audit rules, checked before a connection is acquired or an audit value is
	 * taken.
	 */
	private static void validateAudit(final EntityBinding binding, final WriteOperation operation,
			final WriteOptions options, final Set<String> updateProperties) {
		if (!binding.hasAudit()) {
			return;
		}
		if (operation == WriteOperation.MERGE || operation == WriteOperation.INSERT_NOT_EXISTS) {
			throw unsupported((operation == WriteOperation.MERGE ? "merge" : "insertNotExists") + " refuses "
					+ binding.type().getName() + ", whose audit properties "
					+ binding.audited().stream().map(PropertyBinding::name).toList()
					+ " need to know whether a row is inserted; use insert and update");
		}
		for (final String name : options.getUseDatabaseDefault()) {
			final PropertyBinding property = binding.property(name);
			if (property != null && property.audit() != null && property.audit().application()) {
				throw invalid("useDatabaseDefault cannot name " + name + ", whose audit value the application sets;"
						+ " use AuditSource.DATABASE when the database sets it");
			}
		}
		for (final String name : options.getDefaultWhenNull()) {
			final PropertyBinding property = binding.property(name);
			if (property != null && property.audit() != null) {
				throw invalid("defaultWhenNull cannot name audit property " + name
						+ "; its source decides who sets it, not the value of the input");
			}
		}
		if (updateProperties != null) {
			for (final String name : updateProperties) {
				final PropertyBinding property = binding.property(name);
				if (property == null || property.audit() == null) {
					continue;
				}
				if (!property.audit().application()) {
					throw invalid("updateColumns cannot name " + name + ", whose audit value the database sets");
				}
				if (property.audit().role().created) {
					throw invalid("updateColumns cannot change " + property.audit().role().label() + " property " + name
							+ "; an update keeps the stored value");
				}
			}
		}
	}

	private static PropertyBinding requireProperty(final EntityBinding binding, final String property,
			final String option) {
		final PropertyBinding found = binding.property(property);
		if (found == null) {
			throw invalid(
					option + " names unknown or unmapped property " + property + " of " + binding.type().getName());
		}
		return found;
	}

	// ---- execution --------------------------------------------------------------

	<T> void execute(final Run<T> run, final Connection connection, final Dialect dialect, final List<T> inputs,
			final WriteOptions options, final Set<String> updateProperties, final AuditValues.Capture audit,
			final boolean ownsConnection) throws SQLException {
		final EntityBinding binding = run.binding;
		run.dialect = dialect.toString();
		run.inputCount = inputs.size();
		final List<PropertyBinding> keyProperties = keyProperties(run, binding, dialect, options);
		final Set<PropertyBinding> sequenceProperties = run.operation == WriteOperation.INSERT
				? preallocatableSequenceProperties(binding, dialect)
				: Set.of();
		final List<Shape> shapes = new ArrayList<>(inputs.size());
		for (int i = 0; i < inputs.size(); i++) {
			shapes.add(shape(run, binding, dialect, inputs.get(i), i, options, updateProperties, keyProperties,
					sequenceProperties));
		}
		countDiagnostics(run, dialect);
		final List<Map<String, Object>> audits = audit.values(binding, run.operation, dialect, inputs);
		auditDiagnostics(run);
		if (shapes.stream().anyMatch(s -> needsIdentityInsert(run.operation, dialect, s.written()))) {
			if (!ownsConnection && !options.isIdentityInsertInitiallyOff()) {
				throw unsupported(dialect + " needs IDENTITY_INSERT for explicit identity values, and the session state"
						+ " of a caller- or Spring-managed connection is unknown; make sure it is OFF for every table"
						+ " and set WriteOptions.identityInsertInitiallyOff()");
			}
			run.diagnostics.add("IDENTITY_INSERT is ON for " + binding.tableIdentity()
					+ " only while inputs with explicit identity values run");
		}
		final boolean single = inputs.size() == 1;
		final boolean needsKeys = shapes.stream().anyMatch(s -> !s.generatedToRead().isEmpty());
		final boolean mergeReturning = run.operation == WriteOperation.MERGE && needsKeys;
		if (needsKeys && !mergeReturning && dialect.requiresExplicitIdentityValuesForGeneratedKeys()) {
			throw unsupported(dialect + " cannot return generated identity values in input order;"
					+ " supply the values with preserveGeneratedValues()");
		}
		final boolean batchKeys = !mergeReturning && dialect.supportsBatchExecuteGeneratedKeys()
				&& dialect.getMaxGeneratedKeysBatchSize() > 1;
		int batchSize = options.getBatchSize();
		if (needsKeys && !single) {
			if (batchKeys) {
				if (dialect.getMaxGeneratedKeysBatchSize() < batchSize) {
					batchSize = dialect.getMaxGeneratedKeysBatchSize();
					run.diagnostics.add("Batch size reduced to " + batchSize + " by the dialect generated-key limit");
				}
			} else if (mergeReturning) {
				run.diagnostics.add("Returning generated values from merge executes one statement per input");
			} else {
				run.diagnostics.add(dialect + " cannot map batched generated keys to inputs;"
						+ " inputs needing generated values run one statement each");
			}
		}
		final boolean dynamic = !options.getDefaultWhenNull().isEmpty()
				|| (options.isPreserveGeneratedValues() && binding.properties().stream().anyMatch(p -> p.generated()));
		if (!single) {
			run.diagnostics.add("Effective batch size " + batchSize
					+ (dynamic ? "; batches flush when the per-row SQL shape changes, keeping input order"
							: "; fixed SQL shape"));
		}
		final List<Map<String, Object>> preallocated = preallocateSequences(run, connection, dialect, binding, inputs,
				shapes);
		final List<Map<String, Object>> versions = versions(run, binding, inputs);
		final Batch<T> batch = new Batch<>(run, connection, dialect, batchSize);
		Plan previous = null;
		try {
			for (int i = 0; i < inputs.size(); i++) {
				final Shape shape = shapes.get(i);
				// Neighboring inputs usually have the same shape.
				final Plan plan = previous != null && previous.matches(shape) ? previous
						: plan(binding, run.operation, dialect, shape, keyProperties, options.getUpdateColumns());
				previous = plan;
				final T input = inputs.get(i);
				final Map<String, Object> allocated = preallocated.get(i);
				final Map<String, Object> auditValues = audits.get(i);
				final Row row = plan.projection().newRow();
				for (final PropertyBinding property : plan.written()) {
					final String col = property.column().getName();
					final Object value = allocated.containsKey(col) ? allocated.get(col)
							: auditValues.containsKey(col) ? auditValues.get(col)
									: run.operation == WriteOperation.INSERT && versions.get(i).containsKey(col)
											? versions.get(i).get(col)
											: property.get(input);
					try {
						row.put(col, property.columnValue(value));
					} catch (final MappingException e) {
						final String diagnostic = "Input " + i + ", column '" + col + "': " + e.getMessage();
						run.diagnostics.add(diagnostic);
						throw new WriteFailure(WriteException.Reason.INVALID_INPUT, diagnostic, e);
					}
				}
				final SqlParameterCollection parameters = plan.node().eval(row, SqlEvaluationOptions.of(dialect));
				final boolean perRowKeys = !plan.generatedToRead().isEmpty() && !batchKeys;
				final WriteStrategy strategy = single ? WriteStrategy.SINGLE_STATEMENT
						: perRowKeys ? WriteStrategy.PER_ROW_GENERATED_KEYS
								: !plan.generatedToRead().isEmpty() ? WriteStrategy.JDBC_BATCH_WITH_GENERATED_KEYS
										: dynamic ? WriteStrategy.DYNAMIC_SHAPE_BATCH : WriteStrategy.JDBC_BATCH;
				run.strategies.add(strategy);
				batch.add(i, input, plan, parameters,
						combineGenerated(combineGenerated(allocated, versions.get(i)), auditValues),
						single || perRowKeys, options);
			}
			batch.flush(options);
		} catch (final SQLException | RuntimeException | Error e) {
			final String failedSql = run.failedSql;
			try {
				batch.close();
			} catch (final SQLException | RuntimeException cleanup) {
				e.addSuppressed(cleanup);
			}
			// A failed cleanup is not the statement of this failure.
			run.failedSql = failedSql;
			throw e;
		}
		batch.close();
	}

	/**
	 * The version column value that each input has after the write; empty when the
	 * write does not change the input's version. Nothing is executed before every
	 * version is valid.
	 */
	private static <T> List<Map<String, Object>> versions(final Run<T> run, final EntityBinding binding,
			final List<T> inputs) {
		final PropertyBinding version = binding.version();
		if (version == null) {
			return java.util.Collections.nCopies(inputs.size(), Map.of());
		}
		final List<Map<String, Object>> list = new ArrayList<>(inputs.size());
		for (int i = 0; i < inputs.size(); i++) {
			final Object current = version.get(inputs.get(i));
			if (run.operation == WriteOperation.INSERT) {
				list.add(current == null ? Map.of(version.column().getName(), version.initialVersion()) : Map.of());
				continue;
			}
			if (current == null) {
				throw invalid("Input " + i + " has a null version property " + version.name()
						+ "; read the row before changing it");
			}
			if (run.operation == WriteOperation.DELETE) {
				list.add(Map.of());
				continue;
			}
			final Object next = version.nextVersion(current);
			if (next == null) {
				throw invalid("Version property " + version.name() + " of input " + i + " has reached the maximum of "
						+ version.javaType().getSimpleName());
			}
			list.add(Map.of(version.column().getName(), next));
		}
		return list;
	}

	private static List<PropertyBinding> keyProperties(final Run<?> run, final EntityBinding binding,
			final Dialect dialect, final WriteOptions options) {
		final Table table = binding.table();
		switch (run.operation) {
		case INSERT:
			return List.of();
		case INSERT_NOT_EXISTS:
			if (binding.version() != null) {
				throw unsupported("insertNotExists does not support versioned entities; use insert and update");
			}
			final List<PropertyBinding> insertMatch = options.getMatchKey().isEmpty() ? binding.keys()
					: options.getMatchKey().stream().map(binding::property).toList();
			if (insertMatch.isEmpty() || matchingConstraint(table,
					new HashSet<>(insertMatch.stream().map(p -> p.column().getName()).toList())) == null) {
				throw unsupported("insertNotExists needs a mapped primary key or declared unique constraint;"
						+ " set WriteOptions.matchKey(...) when the primary key is generated");
			}
			run.matchKey = insertMatch.stream().map(p -> p.column().getName()).toList();
			run.diagnostics.add("INSERT SELECT WHERE NOT EXISTS on " + run.matchKey
					+ "; 0 means skipped, unknown counts stay unknown; generated values are not returned");
			run.diagnostics.add(
					"Concurrent inserts can raise a unique violation; the client does not retry or ignore conflicts");
			return insertMatch;
		case UPDATE:
		case DELETE:
			if (binding.keys().isEmpty()) {
				throw unsupported("Table " + binding.tableIdentity() + " has no primary key in the Schema;"
						+ " use SQL for set-based " + run.operation.name().toLowerCase(java.util.Locale.ROOT));
			}
			run.matchKey = binding.keys().stream().map(p -> p.column().getName()).toList();
			return binding.keys();
		case MERGE:
		default:
			if (binding.version() != null) {
				throw unsupported("merge cannot check version property " + binding.version().name() + " of "
						+ binding.type().getName() + "; use insert and update");
			}
			final NativeUpsertStrategy upsert = dialect.getNativeUpsertStrategy();
			if (upsert == null) {
				throw unsupported(dialect + " has no verified native UPSERT; merge is refused rather than emulated"
						+ " with SELECT-then-INSERT or UPDATE-then-INSERT");
			}
			run.upsert = upsert;
			final List<PropertyBinding> match;
			if (options.getMatchKey().isEmpty()) {
				if (binding.keys().isEmpty()) {
					throw unsupported("Table " + binding.tableIdentity()
							+ " has no primary key in the Schema; set WriteOptions.matchKey(...)");
				}
				match = binding.keys();
			} else {
				match = options.getMatchKey().stream().map(binding::property).toList();
			}
			final Set<String> matchColumns = new HashSet<>(match.stream().map(p -> p.column().getName()).toList());
			final UniqueConstraint constraint = matchingConstraint(table, matchColumns);
			if (constraint == null) {
				throw unsupported("Merge match key " + matchColumns + " is not the primary key or a unique"
						+ " constraint of " + binding.tableIdentity());
			}
			if ((upsert == NativeUpsertStrategy.INSERT_ON_CONFLICT
					|| (options.isReturnGeneratedValues() && dialect.requiresNamedConstraintForMergeReturning()))
					&& constraint.getName() == null) {
				throw unsupported("INSERT ON CONFLICT needs the name of constraint " + matchColumns + " in the Schema");
			}
			if (upsert == NativeUpsertStrategy.INSERT_OR_UPDATE) {
				if (!constraint.isPrimaryKey()) {
					throw unsupported(dialect + " INSERT OR UPDATE matches the primary key only, not unique constraint "
							+ matchColumns);
				}
				if (!options.getUpdateColumns().isEmpty()) {
					throw unsupported(dialect
							+ " INSERT OR UPDATE writes the same columns on insert and update; updateColumns is not supported");
				}
			}
			if (upsert.matchesAnyUniqueKey()) {
				final int keys = uniqueKeyCount(table);
				if (keys != 1) {
					throw unsupported(dialect + " " + upsert + " matches any of the " + keys + " primary/unique keys"
							+ " of " + binding.tableIdentity() + ", not only " + matchColumns + "; merge is refused");
				}
			}
			if (!constraint.isPrimaryKey()) {
				for (final PropertyBinding key : binding.keys()) {
					if (!matchColumns.contains(key.column().getName()) && !key.generated()) {
						throw unsupported("Merge on " + matchColumns + " would update primary-key column "
								+ key.column().getName() + "; primary-key mutation is not supported");
					}
				}
			}
			if (options.isExpectOne() && !upsert.affectedCountIsRowCount()) {
				throw unsupported("expectOne cannot be checked for " + upsert
						+ ", whose affected count encodes the insert or update branch");
			}
			run.matchKey = match.stream().map(p -> p.column().getName()).toList();
			if (options.isReturnGeneratedValues()) {
				if (!dialect.supportsMergeReturningResultSet()) {
					throw unsupported(dialect + " does not support returning generated values from merge");
				}
				final boolean hasGeneratedToRead = binding.properties().stream()
						.anyMatch(p -> !matchColumns.contains(p.column().getName()) && p.generated());
				if (hasGeneratedToRead) {
					final Set<String> primaryColumns = new HashSet<>(
							binding.keys().stream().map(p -> p.column().getName()).toList());
					final boolean hasUpdates = !options.getUpdateColumns().isEmpty()
							|| binding.properties().stream().anyMatch(p -> !matchColumns.contains(p.column().getName())
									&& !primaryColumns.contains(p.column().getName()) && p.writable()
									&& !p.generated());
					if (!hasUpdates) {
						throw unsupported("merge with returnGeneratedValues requires at least one updateable non-key"
								+ " column so existing rows return a row");
					}
				}
				run.diagnostics.add("Native UPSERT " + upsert + " on "
						+ (constraint.isPrimaryKey() ? "primary key" : "unique constraint " + constraint.getName())
						+ " " + run.matchKey
						+ (hasGeneratedToRead
								? "; returning generated values via " + dialect + " result set"
								: "; returnGeneratedValues requested, but no generated non-key columns are mapped"));
			} else {
				run.diagnostics.add("Native UPSERT " + upsert + " on "
						+ (constraint.isPrimaryKey() ? "primary key" : "unique constraint " + constraint.getName())
						+ " " + run.matchKey + "; generated values are not reported for merge");
			}
			if (upsert == NativeUpsertStrategy.MERGE_STATEMENT) {
				run.diagnostics.add("MERGE can raise a unique violation when a concurrent transaction inserts"
						+ " the same key; the client does not retry");
			}
			return match;
		}
	}

	static UniqueConstraint matchingConstraint(final Table table, final Set<String> columns) {
		for (final UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			final Set<String> names = new HashSet<>(constraint.getColumns().stream().map(c -> c.getName()).toList());
			if (names.equals(columns)) {
				return constraint;
			}
		}
		return null;
	}

	static int uniqueKeyCount(final Table table) {
		final Set<Set<String>> keys = new HashSet<>();
		for (final UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			keys.add(new HashSet<>(constraint.getColumns().stream().map(c -> c.getName()).toList()));
		}
		for (final Index index : table.getIndexes()) {
			if (index.isUnique()) {
				keys.add(new HashSet<>(index.getColumns().stream().map(c -> c.getName()).toList()));
			}
		}
		return keys.size();
	}

	private static void auditDiagnostics(final Run<?> run) {
		final EntityBinding binding = run.binding;
		if (!binding.hasAudit() || run.operation == WriteOperation.DELETE) {
			return;
		}
		final List<String> application = binding.audited().stream().filter(
				p -> p.audit().application() && (run.operation == WriteOperation.INSERT || !p.audit().role().created))
				.map(p -> p.column().getName()).toList();
		if (!application.isEmpty()) {
			run.diagnostics.add("Audit values of " + application + " are set by the client, one time and actor for"
					+ " the call; they are not database commit times");
		}
		final List<String> database = binding.audited().stream().filter(p -> !p.audit().application())
				.map(p -> p.column().getName()).toList();
		if (!database.isEmpty()) {
			run.diagnostics.add("Audit columns " + database + " are left to the database and not read back;"
					+ " read the row again for their values");
		}
	}

	private static void countDiagnostics(final Run<?> run, final Dialect dialect) {
		if (run.operation == WriteOperation.UPDATE) {
			run.diagnostics.add("Affected count 0 means no row matched or, for drivers that report changed rather"
					+ " than matched rows, an unchanged row");
		}
		if (run.upsert == NativeUpsertStrategy.INSERT_ON_DUPLICATE_KEY) {
			run.diagnostics.add(
					"Affected counts follow " + run.upsert + ": 1 inserted, 2 updated, 0 unchanged (driver defaults)");
		}
	}

	private static <T> Shape shape(final Run<T> run, final EntityBinding binding, final Dialect dialect, final T input,
			final int ordinal, final WriteOptions options, final Set<String> updateProperties,
			final List<PropertyBinding> keyProperties, final Set<PropertyBinding> sequenceProperties) {
		if (input == null) {
			throw invalid("Input " + ordinal + " is null");
		}
		for (final PropertyBinding key : keyProperties) {
			if (key.get(input) == null) {
				throw invalid("Input " + ordinal + " has a null "
						+ (run.operation == WriteOperation.MERGE ? "merge match-key" : "primary-key") + " property "
						+ key.name()
						+ (run.operation == WriteOperation.MERGE ? "; use insert for new rows with generated keys"
								: ""));
			}
		}
		final List<PropertyBinding> written = new ArrayList<>();
		final List<PropertyBinding> generatedToRead = new ArrayList<>();
		final List<PropertyBinding> sequenceAllocated = new ArrayList<>();
		switch (run.operation) {
		case INSERT:
		case INSERT_NOT_EXISTS:
			for (final PropertyBinding property : binding.properties()) {
				if (!property.writable() || property.audit() != null && !property.audit().application()) {
					continue;
				}
				if (options.getUseDatabaseDefault().contains(property.name())) {
					if (property.generated() && run.operation == WriteOperation.INSERT) {
						generatedToRead.add(property);
					}
					continue;
				}
				final Object value = property.get(input);
				if (property.generated()) {
					if (property.javaType().isPrimitive()) {
						throw invalid("Generated property " + property.name() + " of " + binding.type().getName()
								+ " is primitive, so an unset value cannot be told apart; use a wrapper type");
					}
					if (value == null) {
						if (run.operation == WriteOperation.INSERT_NOT_EXISTS) {
							// Database defaults generate values only if the row is actually inserted.
							continue;
						}
						if (sequenceProperties.contains(property)) {
							written.add(property);
							sequenceAllocated.add(property);
						} else if (property.column().isIdentity()
								&& dialect.requiresIdentitySequenceForGeneratedKeys()) {
							throw unsupported(dialect + " cannot return generated identity values for "
									+ binding.tableIdentity() + "." + property.column().getName()
									+ "; associate an explicit sequence with the column or supply explicit values"
									+ " with preserveGeneratedValues()");
						} else {
							generatedToRead.add(property);
						}
						continue;
					}
					if (!options.isPreserveGeneratedValues()) {
						throw invalid("Input " + ordinal + " supplies generated property " + property.name()
								+ "; leave it null or set WriteOptions.preserveGeneratedValues()");
					}
					written.add(property);
					continue;
				}
				if (value == null && options.getDefaultWhenNull().contains(property.name())) {
					continue;
				}
				written.add(property);
			}
			if (!binding.isRecord()) {
				for (final PropertyBinding property : generatedToRead) {
					if (!property.canAssign()) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Generated property "
								+ property.name() + " of " + binding.type().getName() + " has no setter or field",
								null);
					}
				}
				for (final PropertyBinding property : sequenceAllocated) {
					if (!property.canAssign()) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Generated property "
								+ property.name() + " of " + binding.type().getName() + " has no setter or field",
								null);
					}
				}
			}
			if (written.isEmpty()) {
				throw unsupported("Input " + ordinal + " writes no column; INSERT of only defaults is not supported");
			}
			if (run.operation == WriteOperation.INSERT_NOT_EXISTS) {
				if (!written.containsAll(keyProperties)) {
					throw invalid(
							"insertNotExists must insert every match-key property explicitly; do not omit keys with defaults");
				}
				return new Shape(written, List.of(), List.of());
			}
			return new Shape(written, generatedToRead, sequenceAllocated);
		case UPDATE:
			for (final PropertyBinding property : binding.properties()) {
				if (property.key() || property.version()) {
					written.add(property);
				} else if (property.audit() != null) {
					// Created values are kept; the database sets its own audit columns.
					if (property.audit().application() && !property.audit().role().created) {
						written.add(property);
					}
				} else if (updateProperties != null ? updateProperties.contains(property.name())
						: property.writable() && !property.generated()) {
					written.add(property);
				}
			}
			if (written.size() == keyProperties.size()) {
				throw unsupported("Nothing to update: " + binding.type().getName() + " maps only key columns");
			}
			return new Shape(written, List.of(), List.of());
		case DELETE:
			if (binding.version() == null) {
				return new Shape(keyProperties, List.of(), List.of());
			}
			written.addAll(keyProperties);
			written.add(binding.version());
			return new Shape(written, List.of(), List.of());
		case MERGE:
		default:
			for (final PropertyBinding property : binding.properties()) {
				if (keyProperties.contains(property)) {
					written.add(property);
				} else if (property.writable() && !property.generated()) {
					written.add(property);
				} else if (options.isReturnGeneratedValues() && property.generated()) {
					if (property.javaType().isPrimitive()) {
						throw invalid("Generated property " + property.name() + " of " + binding.type().getName()
								+ " is primitive, so an unset value cannot be told apart; use a wrapper type");
					}
					if (property.get(input) != null) {
						throw invalid("Input " + ordinal + " supplies generated property " + property.name()
								+ "; leave it null when returnGeneratedValues() is enabled");
					}
					generatedToRead.add(property);
				}
			}
			if (!binding.isRecord()) {
				for (final PropertyBinding property : generatedToRead) {
					if (!property.canAssign()) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Generated property "
								+ property.name() + " of " + binding.type().getName() + " has no setter or field",
								null);
					}
				}
			}
			return new Shape(written, generatedToRead, List.of());
		}
	}

	private Plan plan(final EntityBinding binding, final WriteOperation operation, final Dialect dialect,
			final Shape shape, final List<PropertyBinding> keyProperties, final Set<String> updateColumns) {
		final List<String> columns = shape.written().stream().map(p -> p.column().getName()).toList();
		final String key = String.join(",", keyProperties.stream().map(p -> p.column().getName()).toList());
		final boolean returningResultSet = operation == WriteOperation.MERGE && !shape.generatedToRead().isEmpty();
		final PlanKey planKey = new PlanKey(binding, operation, columns, key, dialect, updateColumns,
				returningResultSet);
		final Plan cached = plans.get(planKey);
		if (cached != null) {
			return new Plan(cached.projection(), cached.node(), shape.written(), shape.generatedToRead(),
					cached.identityInsert(), cached.returningResultSet(), cached.targetTableAlias());
		}
		final Plan plan = createPlan(binding, operation, dialect, shape, keyProperties, updateColumns,
				returningResultSet);
		plans.putIfAbsent(planKey, plan);
		return plan;
	}

	private static Plan createPlan(final EntityBinding binding, final WriteOperation operation, final Dialect dialect,
			final Shape shape, final List<PropertyBinding> keyProperties, final Set<String> updateColumns,
			final boolean returningResultSet) {
		final Table table = binding.table();
		final Table projection = projection(table, shape.written());
		final Set<String> keyColumns = new HashSet<>(keyProperties.stream().map(p -> p.column().getName()).toList());
		final UniqueConstraint keyConstraint = keyColumns.isEmpty() ? null : matchingConstraint(table, keyColumns);
		final Column[] keys = keyProperties.stream().map(p -> projection.getColumns().get(p.column().getName()))
				.toArray(Column[]::new);
		final boolean primary = keyConstraint == null || keyConstraint.isPrimaryKey();
		if (keys.length > 0) {
			final String name = keyConstraint != null ? keyConstraint.getName() : null;
			if (primary) {
				projection.setPrimaryKey(name, keys);
			} else {
				projection.getConstraints().addUniqueConstraint(name, keys);
			}
		}
		final String versionColumn = binding.version() != null
				&& (operation == WriteOperation.UPDATE || operation == WriteOperation.DELETE)
						? binding.version().column().getName()
						: null;
		final SqlFactoryRegistry registry = registry(dialect, table, primary, versionColumn);
		if (!updateColumns.isEmpty()) {
			final Set<String> names = updateColumns.stream().map(name -> binding.property(name).column().getName())
					.collect(java.util.stream.Collectors.toSet());
			registry.getTableOptions().setUpdateableColumn(c -> names.contains(c.getName()));
		}
		final SqlType sqlType = switch (operation) {
		case INSERT -> SqlType.INSERT;
		case INSERT_NOT_EXISTS -> SqlType.INSERT_SELECT_NOT_EXISTS;
		case UPDATE -> SqlType.UPDATE;
		case DELETE -> SqlType.DELETE;
		case MERGE -> SqlType.MERGE;
		};
		final List<SqlNode> nodes;
		try {
			nodes = returningResultSet ? dialect.createMergeReturningSqlNodes(registry, projection)
					: registry.createSqlNodes(projection, sqlType);
		} catch (final RuntimeException e) {
			throw new WriteFailure(WriteException.Reason.UNSUPPORTED,
					dialect + " cannot generate " + sqlType + " for " + binding.tableIdentity() + ": " + e, e);
		}
		if (nodes.size() != 1) {
			throw unsupported(dialect + " generated " + nodes.size() + " statements for " + sqlType + " of "
					+ binding.tableIdentity() + "; exactly one is required");
		}
		final IdentityInsert identityInsert = needsIdentityInsert(operation, dialect, shape.written())
				? new IdentityInsert(sessionSql(registry, projection, SqlType.IDENTITY_ON, dialect),
						sessionSql(registry, projection, SqlType.IDENTITY_OFF, dialect))
				: null;
		String targetTableAlias = null;
		if (returningResultSet) {
			final SqlFactory<Table> factory = registry.getSqlFactory(projection, sqlType);
			if (factory instanceof AbstractMergeTableFactory<?> mergeFactory) {
				targetTableAlias = mergeFactory.getTargetTableAlias();
			}
		}
		return new Plan(projection, nodes.get(0), shape.written(), shape.generatedToRead(), identityInsert,
				returningResultSet, targetTableAlias);
	}

	/**
	 * SQL factories that write the given values as they are and match rows by the
	 * primary key or else the unique key.
	 */
	static SqlFactoryRegistry registry(final Dialect dialect, final Table table, final boolean primary,
			final String versionColumn) {
		final SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		final var tableOptions = registry.getTableOptions();
		tableOptions.setCreatedAtColumn(c -> false);
		tableOptions.setUpdatedAtColumn(c -> false);
		tableOptions.setOptimisticLockColumn((Column c) -> c.getName().equals(versionColumn));
		tableOptions.setStrictOptimisticLock(true);
		tableOptions.setAutoIncrementColumn(c -> false);
		final ColumnSelectionStrategy strategy = primary ? ColumnSelectionStrategy.PRIMARY_KEY
				: ColumnSelectionStrategy.UNIQUE_KEY;
		tableOptions.setUpdateKeyColumnsMatchingStrategy(t -> strategy);
		tableOptions.setDeleteKeyColumnsMatchingStrategy(t -> strategy);
		tableOptions.setMergeKeyColumnsMatchingStrategy(t -> strategy);
		tableOptions.setInsertSelectNotExistsKeyColumnsMatchingStrategy(t -> strategy);
		return registry;
	}

	/**
	 * A table with only the columns of the properties, in table order and without
	 * constraints, as input of the SQL factories.
	 */
	static Table projection(final Table table, final List<PropertyBinding> properties) {
		return projection(table, new HashSet<>(properties.stream().map(p -> p.column().getName()).toList()));
	}

	static Table projection(final Table table, final Set<String> names) {
		final Table projection = new Table(table.getName());
		projection.setSchemaName(table.getSchemaName());
		projection.setCatalogName(table.getCatalogName());
		for (final Column column : table.getColumns()) {
			if (names.contains(column.getName())) {
				final Column copy = column.clone();
				copy.setIdentity(false);
				copy.setSequenceName(null);
				copy.setDefaultValue(null);
				copy.setFormula(null);
				copy.setRemarks(null);
				projection.getColumns().add(copy);
			}
		}
		return projection;
	}

	private static boolean needsIdentityInsert(final WriteOperation operation, final Dialect dialect,
			final List<PropertyBinding> written) {
		return (operation == WriteOperation.INSERT || operation == WriteOperation.MERGE
				|| operation == WriteOperation.INSERT_NOT_EXISTS)
				&& dialect.requiresSessionSettingForExplicitIdentityValues()
				&& written.stream().anyMatch(p -> p.column().isIdentity());
	}

	private static String sessionSql(final SqlFactoryRegistry registry, final Table table, final SqlType sqlType,
			final Dialect dialect) {
		final List<SqlOperation> operations = registry.createSql(table, sqlType);
		if (operations.size() != 1) {
			throw unsupported(dialect + " cannot generate " + sqlType + " for " + table.getName());
		}
		return operations.get(0).getSqlText();
	}

	// ---- batches ----------------------------------------------------------------

	private Set<PropertyBinding> preallocatableSequenceProperties(final EntityBinding binding, final Dialect dialect) {
		Set<PropertyBinding> properties = null;
		for (final PropertyBinding property : binding.properties()) {
			if (property.generated() && sequencePlan(binding, property, dialect).isPresent()) {
				if (properties == null) {
					properties = new HashSet<>();
				}
				properties.add(property);
			}
		}
		return properties == null ? Set.of() : properties;
	}

	private Optional<SequencePlan> sequencePlan(final EntityBinding binding, final PropertyBinding property,
			final Dialect dialect) {
		final Column column = property.column();
		if (column.getSequenceName() == null) {
			return Optional.empty();
		}
		return sequencePlans.computeIfAbsent(new SequenceKey(binding, column.getName(), dialect),
				key -> createSequencePlan(binding.table(), column, dialect));
	}

	private static Optional<SequencePlan> createSequencePlan(final Table table, final Column column,
			final Dialect dialect) {
		if (column.isIdentity()) {
			if (column.getIdentityGenerationType() == IdentityGenerationType.Always
					|| !dialect.supportsIdentitySequencePreallocation()) {
				return Optional.empty();
			}
		} else if (!dialect.supportsSequencePreallocation()) {
			return Optional.empty();
		}
		final Sequence sequence = resolveSequence(table, column);
		return dialect.createSqlFactoryRegistry().createSqlNodes(sequence, SqlType.SEQUENCE_NEXT_VALUES).stream()
				.findFirst().map(node -> new SequencePlan(sequence, node));
	}

	private static Sequence resolveSequence(final Table table, final Column column) {
		final Sequence existing = column.getSequence();
		if (existing != null) {
			return existing;
		}
		final Sequence sequence = new Sequence(column.getSequenceName());
		sequence.setSchemaName(
				column.getSequenceSchemaName() != null ? column.getSequenceSchemaName() : table.getSchemaName());
		return sequence;
	}

	private <T> List<Map<String, Object>> preallocateSequences(final Run<T> run, final Connection connection,
			final Dialect dialect, final EntityBinding binding, final List<T> inputs, final List<Shape> shapes)
			throws SQLException {
		final Map<PropertyBinding, List<Integer>> needed = new LinkedHashMap<>();
		for (int i = 0; i < shapes.size(); i++) {
			for (final PropertyBinding property : shapes.get(i).sequenceAllocated()) {
				needed.computeIfAbsent(property, p -> new ArrayList<>()).add(i);
			}
		}
		final List<Map<String, Object>> allocated = new ArrayList<>(inputs.size());
		for (int i = 0; i < inputs.size(); i++) {
			allocated.add(needed.isEmpty() ? Map.of() : new LinkedHashMap<>());
		}
		if (needed.isEmpty()) {
			return allocated;
		}
		for (final Map.Entry<PropertyBinding, List<Integer>> entry : needed.entrySet()) {
			final PropertyBinding property = entry.getKey();
			final List<Integer> ordinals = entry.getValue();
			final SequencePlan plan = sequencePlan(binding, property, dialect).orElseThrow();
			final Sequence sequence = plan.sequence();
			final List<Object> rawValues;
			try (SequenceGenerator generator = new SequenceGenerator(connection, dialect, sequence,
					plan.nextValues())) {
				rawValues = generator.get(ordinals.size());
			}
			if (rawValues.size() != ordinals.size()) {
				throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Sequence " + sequence.getName()
						+ " returned " + rawValues.size() + " values for " + ordinals.size() + " inputs", null);
			}
			for (int j = 0; j < ordinals.size(); j++) {
				final int ordinal = ordinals.get(j);
				final Object raw = rawValues.get(j);
				final Object value;
				try {
					value = raw == null ? null : client.converters().convertObject(raw, boxed(property.javaType()));
				} catch (final RuntimeException e) {
					throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Cannot convert sequence value for "
							+ property.name() + " of input " + ordinal + ": " + e.getMessage(), e);
				}
				allocated.get(ordinal).put(property.column().getName(), value);
				if (!binding.isRecord()) {
					try {
						property.set(inputs.get(ordinal), value);
					} catch (final RuntimeException e) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
								"Cannot write sequence value for " + property.name() + " back to input " + ordinal
										+ ": " + e.getMessage(),
								e);
					}
				}
			}
			run.diagnostics.add("Preallocated " + ordinals.size() + " value(s) from sequence " + sequence.getName()
					+ " for " + property.column().getName());
		}
		return allocated;
	}

	private static Map<String, Object> combineGenerated(final Map<String, Object> preallocated,
			final Map<String, Object> generated) {
		if (preallocated == null || preallocated.isEmpty()) {
			return generated;
		}
		if (generated == null || generated.isEmpty()) {
			return preallocated;
		}
		final Map<String, Object> combined = new LinkedHashMap<>(preallocated);
		combined.putAll(generated);
		return combined;
	}

	private record Pending<T>(int ordinal, T input, Plan plan, SqlParameterCollection parameters,
			Map<String, Object> preallocated) {
	}

	private final class Batch<T> {
		private final Run<T> run;
		private final Connection connection;
		private final Dialect dialect;
		private final int batchSize;
		private final List<Pending<T>> pending = new ArrayList<>();
		private PreparedStatement statement;
		private String statementSql;
		private boolean statementReturnsKeys;
		private boolean statementReturnsResultSet;
		/** The setting that is currently ON, or null. */
		private IdentityInsert identityInsert;

		Batch(final Run<T> run, final Connection connection, final Dialect dialect, final int batchSize) {
			this.run = run;
			this.connection = connection;
			this.dialect = dialect;
			this.batchSize = batchSize;
		}

		void add(final int ordinal, final T input, final Plan plan, final SqlParameterCollection parameters,
				final Map<String, Object> preallocated, final boolean immediate, final WriteOptions options)
				throws SQLException {
			final String sql = resolveSql(plan, parameters);
			try {
				addInput(ordinal, input, plan, sql, parameters, preallocated, immediate, options);
			} catch (final SQLException | RuntimeException e) {
				failed(sql);
				throw e;
			}
		}

		private String resolveSql(final Plan plan, final SqlParameterCollection parameters) {
			final String baseSql = parameters.getSql();
			if (!plan.returningResultSet()) {
				return baseSql;
			}
			final List<Column> returningColumns = plan.generatedToRead().stream().map(PropertyBinding::column).toList();
			return dialect.handleMergeReturningSql(run.binding.table(), returningColumns, plan.targetTableAlias(),
					baseSql);
		}

		private void failed(final String sql) {
			if (run.failedSql == null) {
				run.failedSql = sql;
			}
		}

		private void log(final String sql, final SqlParameterCollection parameters) {
			client.sqlLog().statement(run.identity(), sql,
					() -> parameters == null ? List.of() : EvaluatedSql.describeBinds(parameters, true));
		}

		private void addInput(final int ordinal, final T input, final Plan plan, final String sql,
				final SqlParameterCollection parameters, final Map<String, Object> preallocated,
				final boolean immediate, final WriteOptions options) throws SQLException {
			try {
				prepare(plan, sql, options);
				if (client.sqlLog().values()) {
					log(statementSql, parameters);
				}
				JdbcHandlerUtils.setBind(statement, dialect, parameters);
			} catch (final SQLException | RuntimeException | Error e) {
				closeParameters(parameters);
				throw e;
			}
			final boolean returnsKeys = statementReturnsKeys;
			final boolean returnsResultSet = statementReturnsResultSet;
			if (immediate) {
				final Pending<T> item = new Pending<>(ordinal, input, plan, parameters, preallocated);
				if (returnsResultSet) {
					final Map<String, Object> generated;
					try {
						run.executions++;
						try (ResultSet rs = statement.executeQuery()) {
							generated = readReturningRow(rs, item);
						}
					} catch (final SQLException e) {
						throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
								"Input " + ordinal + " failed: " + e.getMessage(), e);
					} finally {
						closeParameters(parameters);
					}
					final int count = run.upsert != null && run.upsert.affectedCountIsRowCount() ? 1
							: Statement.SUCCESS_NO_INFO;
					addEntry(item, count, combineGenerated(preallocated, generated));
					checkCount(ordinal, count, options);
					return;
				}
				final int count;
				try {
					run.executions++;
					count = statement.executeUpdate();
				} catch (final SQLException e) {
					throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
							"Input " + ordinal + " failed: " + e.getMessage(), e);
				} finally {
					closeParameters(parameters);
				}
				final Map<String, Object> generated = returnsKeys ? readKeys(List.of(item)).get(0) : Map.of();
				addEntry(item, count, combineGenerated(preallocated, generated));
				checkCount(ordinal, count, options);
				return;
			}
			pending.add(new Pending<>(ordinal, input, plan, parameters, preallocated));
			statement.addBatch();
			if (pending.size() >= batchSize) {
				flush(options);
			}
		}

		/** Makes the statement match the plan, flushing a batch of another shape. */
		private void prepare(final Plan plan, final String sql, final WriteOptions options) throws SQLException {
			final boolean returnsResultSet = plan.returningResultSet();
			final boolean returnsKeys = !returnsResultSet && !plan.generatedToRead().isEmpty();
			if (statement == null || !sql.equals(statementSql) || returnsKeys != statementReturnsKeys
					|| returnsResultSet != statementReturnsResultSet) {
				flush(options);
				closeStatement();
				switchIdentityInsert(plan.identityInsert());
				if (!client.sqlLog().values()) {
					log(sql, null);
				}
				if (returnsKeys) {
					final String[] keyNames = generatedKeyNames(run.binding.table(), plan, dialect);
					statement = keyNames != null ? connection.prepareStatement(sql, keyNames)
							: connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
				} else {
					statement = connection.prepareStatement(sql);
				}
				statementSql = sql;
				statementReturnsKeys = returnsKeys;
				statementReturnsResultSet = returnsResultSet;
			}
		}

		void flush(final WriteOptions options) throws SQLException {
			if (pending.isEmpty()) {
				return;
			}
			try {
				executePending(options);
			} catch (final SQLException | RuntimeException e) {
				failed(statementSql);
				throw e;
			}
		}

		private void executePending(final WriteOptions options) throws SQLException {
			final List<Pending<T>> rows = new ArrayList<>(pending);
			pending.clear();
			int[] counts;
			try {
				run.executions++;
				counts = statement.executeBatch();
			} catch (final BatchUpdateException e) {
				final int[] partial = e.getUpdateCounts() == null ? new int[0] : e.getUpdateCounts();
				for (int i = 0; i < partial.length && i < rows.size(); i++) {
					if (partial[i] == Statement.EXECUTE_FAILED) {
						// A driver may go on after a failure, so later counts are valid.
						continue;
					}
					addEntry(rows.get(i), partial[i], Map.of());
				}
				throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED, "Batch of inputs "
						+ rows.get(0).ordinal() + ".." + rows.get(rows.size() - 1).ordinal() + " failed;"
						+ " the result has an entry for each input that the driver reported as executed, and the"
						+ " outcome of the others is unknown: " + e.getMessage(), e);
			} catch (final SQLException e) {
				throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
						"Batch of inputs " + rows.get(0).ordinal() + ".." + rows.get(rows.size() - 1).ordinal()
								+ " failed: " + e.getMessage(),
						e);
			} finally {
				rows.forEach(r -> closeParameters(r.parameters()));
			}
			if (counts.length != rows.size()) {
				throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
						"Driver returned " + counts.length + " batch counts for " + rows.size() + " inputs", null);
			}
			for (final int count : counts) {
				if (count == Statement.EXECUTE_FAILED) {
					throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
							"Driver reported EXECUTE_FAILED in a batch", null);
				}
			}
			final List<Map<String, Object>> generated = statementReturnsKeys ? readKeys(rows) : null;
			for (int i = 0; i < rows.size(); i++) {
				final Pending<T> row = rows.get(i);
				addEntry(row, counts[i],
						combineGenerated(row.preallocated(), generated == null ? Map.of() : generated.get(i)));
			}
			for (int i = 0; i < rows.size(); i++) {
				checkCount(rows.get(i).ordinal(), counts[i], options);
			}
		}

		private void addEntry(final Pending<T> item, final int count, final Map<String, Object> generated) {
			final PropertyBinding version = run.binding.version();
			// An update that matched no row, or an unknown number, has no new version
			// or audit values.
			final boolean unconfirmed = (run.operation == WriteOperation.UPDATE || checksVersion()) && count != 1;
			final Map<String, Object> values = unconfirmed ? Map.of() : generated;
			if (unconfirmed && count == Statement.SUCCESS_NO_INFO && run.binding.hasApplicationAudit()
					&& !run.auditCountUnknown) {
				run.auditCountUnknown = true;
				run.diagnostics.add("The driver did not report affected counts, so audit values of those updates are"
						+ " neither reported nor set on the inputs");
			}
			run.entries.add(new WriteResult.Entry<>(item.ordinal(), item.input(),
					count == Statement.SUCCESS_NO_INFO ? OptionalLong.empty() : OptionalLong.of(count), values));
			if (run.binding.isRecord()) {
				return;
			}
			if (version != null && values.containsKey(version.column().getName())) {
				run.writeBacks.add(new PropertyUpdate(version, item.input(), values.get(version.column().getName())));
			}
			for (final PropertyBinding audit : run.binding.audited()) {
				final String column = audit.column().getName();
				if (audit.audit().application() && values.containsKey(column)) {
					run.writeBacks.add(new PropertyUpdate(audit, item.input(), values.get(column)));
				}
			}
		}

		private boolean checksVersion() {
			return run.binding.version() != null
					&& (run.operation == WriteOperation.UPDATE || run.operation == WriteOperation.DELETE);
		}

		private void checkCount(final int ordinal, final int count, final WriteOptions options) {
			if (checksVersion() && count == 0) {
				throw new WriteFailure(WriteException.Reason.VERSION_CONFLICT,
						"Input " + ordinal + " matched no row with its key and version " + run.binding.version().name()
								+ "; another transaction changed or deleted the row since it was read",
						null);
			}
			if (checksVersion() && count == Statement.SUCCESS_NO_INFO) {
				throw new WriteFailure(WriteException.Reason.UNEXPECTED_COUNT,
						"The driver did not report how many rows input " + ordinal
								+ " affected, so a version conflict cannot be detected; write inputs one at a time or"
								+ " configure the driver to return batch counts",
						null);
			}
			final boolean rowCount = run.upsert == null || run.upsert.affectedCountIsRowCount();
			if (rowCount && count > 1) {
				throw new WriteFailure(WriteException.Reason.UNEXPECTED_COUNT, "Input " + ordinal + " affected " + count
						+ " rows; a primary-key write must affect at most one", null);
			}
			if (options.isExpectOne() && count != 1) {
				throw new WriteFailure(WriteException.Reason.UNEXPECTED_COUNT,
						"Input " + ordinal + " affected "
								+ (count == Statement.SUCCESS_NO_INFO ? "an unknown number of" : String.valueOf(count))
								+ " rows; expectOne requires exactly one",
						null);
			}
		}

		private Map<String, Object> readReturningRow(final ResultSet rs, final Pending<T> row) throws SQLException {
			final ResultSetMetaData metaData = rs.getMetaData();
			if (!rs.next()) {
				throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
						"MERGE returning query returned 0 rows for input " + row.ordinal(), null);
			}
			final Map<String, Object> values = readGeneratedRowValues(metaData, rs, row);
			if (rs.next()) {
				throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
						"MERGE returning query returned more than 1 row for input " + row.ordinal(), null);
			}
			return values;
		}

		private List<Map<String, Object>> readKeys(final List<Pending<T>> rows) throws SQLException {
			final List<Map<String, Object>> list = new ArrayList<>();
			try (ResultSet rs = statement.getGeneratedKeys()) {
				final ResultSetMetaData metaData = dialect.getGeneratedKeysMetaData(rs);
				int index = 0;
				while (rs.next()) {
					if (index >= rows.size()) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
								"Driver returned more generated-key rows than inputs", null);
					}
					list.add(readGeneratedRowValues(metaData, rs, rows.get(index++)));
				}
			}
			if (list.size() != rows.size()) {
				throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
						"Driver returned " + list.size() + " generated-key rows for " + rows.size() + " inputs", null);
			}
			return list;
		}

		private Map<String, Object> readGeneratedRowValues(final ResultSetMetaData metaData, final ResultSet rs,
				final Pending<T> row) throws SQLException {
			final Map<String, Object> values = new LinkedHashMap<>();
			for (final PropertyBinding property : row.plan().generatedToRead()) {
				final int column = keyColumn(metaData, property, row.plan().generatedToRead().size());
				final Object raw = rs.getObject(column);
				final Object value;
				try {
					value = raw == null ? null : client.converters().convertObject(raw, boxed(property.javaType()));
				} catch (final RuntimeException e) {
					throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Cannot convert the generated "
							+ property.name() + " of input " + row.ordinal() + ": " + e.getMessage(), e);
				}
				values.put(property.column().getName(), value);
				if (!run.binding.isRecord()) {
					try {
						property.set(row.input(), value);
					} catch (final RuntimeException e) {
						throw new WriteFailure(WriteException.Reason.GENERATED_VALUES, "Cannot write generated "
								+ property.name() + " back to input " + row.ordinal() + ": " + e.getMessage(), e);
					}
				}
			}
			return values;
		}

		void close() throws SQLException {
			pending.forEach(r -> closeParameters(r.parameters()));
			pending.clear();
			Exception failure = null;
			try {
				closeStatement();
			} catch (final SQLException | RuntimeException e) {
				failure = e;
			}
			try {
				switchIdentityInsert(null);
			} catch (final SQLException | RuntimeException e) {
				if (failure != null) {
					e.addSuppressed(failure);
				}
				failure = e;
			}
			if (failure instanceof SQLException e) {
				throw e;
			}
			if (failure instanceof RuntimeException e) {
				throw e;
			}
		}

		/**
		 * Turns the setting on, or off with null. It is sent as a plain statement: a
		 * SET inside a prepared statement ends with that statement's scope.
		 */
		private void switchIdentityInsert(final IdentityInsert wanted) throws SQLException {
			if (java.util.Objects.equals(identityInsert, wanted)) {
				return;
			}
			if (identityInsert != null) {
				final IdentityInsert current = identityInsert;
				identityInsert = null;
				try {
					executeSessionSql(current.off());
				} catch (final SQLException | RuntimeException e) {
					run.sessionStateUnknown = true;
					run.diagnostics.add("IDENTITY_INSERT could not be turned OFF; the session state is unknown."
							+ " The owner of a borrowed connection must reset or discard it");
					throw new WriteFailure(WriteException.Reason.SESSION_STATE,
							"Cannot restore the session with " + current.off() + ": " + e.getMessage(), e);
				}
			}
			if (wanted != null) {
				try {
					executeSessionSql(wanted.on());
				} catch (final SQLException e) {
					// A timeout or lost reply can leave it ON, so an owned connection is discarded.
					run.sessionStateUnknown = true;
					throw new WriteFailure(WriteException.Reason.EXECUTION_FAILED,
							"Cannot enable explicit identity" + " values with " + wanted.on() + ": " + e.getMessage(),
							e);
				}
				identityInsert = wanted;
			}
		}

		private void executeSessionSql(final String sql) throws SQLException {
			log(sql, null);
			try (Statement session = connection.createStatement()) {
				session.execute(sql);
			} catch (final SQLException | RuntimeException e) {
				failed(sql);
				throw e;
			}
		}

		private void closeParameters(final SqlParameterCollection parameters) {
			try {
				parameters.close();
			} catch (final java.io.IOException e) {
				run.diagnostics.add("Closing bind resources failed: " + e);
			}
		}

		private void closeStatement() throws SQLException {
			if (statement != null) {
				final PreparedStatement current = statement;
				statement = null;
				current.close();
			}
		}
	}

	private static int keyColumn(final ResultSetMetaData metaData, final PropertyBinding property, final int expected)
			throws SQLException {
		final int count = metaData.getColumnCount();
		for (int i = 1; i <= count; i++) {
			if (property.column().getName().equalsIgnoreCase(metaData.getColumnLabel(i))) {
				return i;
			}
		}
		if (count == 1 && expected == 1) {
			return 1;
		}
		throw new WriteFailure(WriteException.Reason.GENERATED_VALUES,
				"Generated-key result has no column " + property.column().getName() + " and its order is ambiguous",
				null);
	}

	private static String[] generatedKeyNames(final Table table, final Plan plan, final Dialect dialect) {
		if (plan.generatedToRead().size() == 1) {
			final Column column = plan.generatedToRead().get(0).column();
			final String[] names = dialect.getGeneratedKeyColumnNames(table, column);
			if (names != null && names.length > 0) {
				return names;
			}
			if (column.isIdentity() && !dialect.supportsGeneratedKeyColumnNames()) {
				return null;
			}
		}
		return plan.generatedToRead().stream().map(p -> p.column().getName()).toArray(String[]::new);
	}

	private static Class<?> boxed(final Class<?> type) {
		if (!type.isPrimitive()) {
			return type;
		}
		return switch (type.getName()) {
		case "int" -> Integer.class;
		case "long" -> Long.class;
		case "short" -> Short.class;
		case "byte" -> Byte.class;
		case "boolean" -> Boolean.class;
		case "char" -> Character.class;
		case "float" -> Float.class;
		case "double" -> Double.class;
		default -> type;
		};
	}

	static <T> void requireSameBinding(final List<T> inputs, final EntityBinding binding,
			final Function<Class<?>, EntityBinding> bindings) {
		for (int i = 0; i < inputs.size(); i++) {
			final T input = inputs.get(i);
			if (input == null) {
				throw invalid("Input " + i + " is null");
			}
			if (!binding.type().isInstance(input)) {
				throw invalid(
						"Input " + i + " is a " + input.getClass().getName() + ", not " + binding.type().getName());
			}
			final EntityBinding own = bindings.apply(input.getClass());
			if (own != binding) {
				throw invalid("Input " + i + " is a " + input.getClass().getName() + ", which is mapped to "
						+ own.tableIdentity() + ", not to " + binding.tableIdentity() + "; write it separately");
			}
		}
	}
}
