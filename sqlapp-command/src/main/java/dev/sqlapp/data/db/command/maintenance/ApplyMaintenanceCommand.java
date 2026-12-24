package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.partition.ApprovedPlanFile;
import dev.sqlapp.data.db.command.partition.FileRunRecorder;
import dev.sqlapp.data.db.command.partition.PartitionCatalogReader;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.partition.PartitionApplier;
import dev.sqlapp.data.db.partition.PartitionApplyOptions;
import dev.sqlapp.data.db.partition.PartitionApplyResult;
import dev.sqlapp.data.db.partition.PartitionApprovedPlan;
import dev.sqlapp.data.db.partition.PartitionExpiry;
import dev.sqlapp.data.db.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.partition.PartitionPolicy;
import lombok.Getter;
import lombok.Setter;

import tools.jackson.databind.JsonNode;

/**
 * Applies database maintenance from a maintenance policy file, kind by kind in
 * the order of {@link MaintenanceKind}.
 * <p>
 * Partitions: the missing partitions of the current and the coming periods are
 * created. Expired partitions are detached, dropped or moved only when the
 * policy has an {@code expiry} operation and {@link #getAllowedOperations()}
 * allows it; otherwise they are reported. A policy operation that is not
 * allowed fails the run. Rows of a new partition are moved out of the default
 * partition only when the policy asks for it and
 * {@link MaintenanceOperation#PARTITION_DEFAULT_ROW_MOVE} is allowed; otherwise
 * the table is {@code NOT_ALLOWED}.
 * </p>
 * <p>
 * The run is recorded under {@link #getRunDirectory()}, by default
 * {@code <baseDirectory>/maintenance/runs}. When the record cannot be written,
 * nothing is applied. The command fails unless every table, and the expiry of
 * every table, is APPLIED, NO_CHANGE or VERIFIED_APPLIED and every record is
 * written. Expired partitions left for later runs by {@code maxPerRun} do not
 * fail the run; their count is shown. With an approved plan that has no
 * section for a kind, that kind is not applied and is reported as
 * {@code NOT_APPROVED}; this does not fail the run.
 * </p>
 */
@Getter
@Setter
public class ApplyMaintenanceCommand extends AbstractDataSourceCommand {

	/** YAML maintenance policy file. */
	private File policyFile;
	/** Approved plan, written by {@link PlanMaintenanceCommand}, or {@code null}. */
	private File approvedPlanFile;
	/** Kinds to apply; empty for every section of the policy file. */
	private Set<MaintenanceKind> only = Set.of();
	/** Directory of the records, or {@code null} for the default. */
	private File runDirectory;
	/**
	 * Directory the default run directory is under, or {@code null} for the
	 * directory of the policy file.
	 */
	private File baseDirectory;
	/** Longest wait for one lock. */
	private Duration lockTimeout = PartitionApplyOptions.DEFAULT_LOCK_TIMEOUT;
	/**
	 * Longest time of one statement, for the kinds made of short statements
	 * (partitions).
	 */
	private Duration statementTimeout = PartitionApplyOptions.DEFAULT_STATEMENT_TIMEOUT;
	/** Operations the apply may run that remove data or block a table; none by default. */
	private Set<MaintenanceOperation> allowedOperations = Set.of();
	/**
	 * Largest difference of the clocks of the database and the apply for expiry
	 * operations to run.
	 */
	private Duration maxClockSkew = PartitionApplyOptions.DEFAULT_MAX_CLOCK_SKEW;

	private Clock clock = Clock.systemUTC();

	/** Result of the partitions section, or {@code null} when it was not applied. */
	private PartitionApplyResult partitionResult;

	/** Kinds not applied because the approved plan has no section for them. */
	private Set<MaintenanceKind> notApproved = Set.of();

	private Path runRecordDirectory;

	@Override
	protected void doRun() {
		if (policyFile == null) {
			throw new CommandException("policyFile is required");
		}
		final MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read(policyFile);
		final Set<MaintenanceKind> kinds = MaintenanceKinds.select(policies, only);
		final File records = runDirectory();
		final JsonNode approved = approvedPlanFile == null ? null : MaintenancePlanFile.read(approvedPlanFile);
		final Set<MaintenanceKind> skipped = EnumSet.noneOf(MaintenanceKind.class);
		if (approved != null) {
			for (final MaintenanceKind kind : kinds) {
				if (MaintenancePlanFile.section(approved, kind) == null) {
					skipped.add(kind);
					info("[" + kind.sectionName() + "] NOT_APPROVED: the approved plan has no "
							+ kind.sectionName() + " section; nothing of this kind is applied");
				}
			}
		}
		this.notApproved = Set.copyOf(skipped);
		if (kinds.contains(MaintenanceKind.PARTITIONS) && !skipped.contains(MaintenanceKind.PARTITIONS)) {
			applyPartitions(policies.partitions(), records,
					approved == null ? null
							: ApprovedPlanFile.read(MaintenancePlanFile.section(approved, MaintenanceKind.PARTITIONS)));
		}
	}

	private void applyPartitions(final List<PartitionPolicy> policies, final File records,
			final PartitionApprovedPlan approved) {
		final PartitionApplyOptions options = new PartitionApplyOptions(null, lockTimeout, statementTimeout, null,
				approved, expiryActions(allowedOperations), maxClockSkew,
				allowedOperations.contains(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
		final FileRunRecorder recorder = new FileRunRecorder(records.toPath());
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			final Dialect dialect = this.getDialect(connection);
			this.partitionResult = new PartitionApplier(clock).apply(connection, dataSource::getConnection, dialect,
					policies, options, (c, p) -> PartitionCatalogReader.read(c, dialect, p), recorder);
		} catch (final SQLException e) {
			throw new CommandException("Partition maintenance could not be applied: " + e.getMessage(), e);
		} finally {
			this.runRecordDirectory = recorder.getRunDirectory();
			release(dataSource, connection);
		}
		final PartitionApplyResult result = partitionResult;
		info("[" + MaintenanceKind.PARTITIONS.sectionName() + "]" + System.lineSeparator() + summary(result));
		if (!result.isSuccessful()) {
			final Map<PartitionParentApplyResult.Status, Integer> summary = result.summary();
			throw new CommandException("Partition maintenance was not fully applied: " + summary + ", expiry "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.expiry().status()).toList()
					+ ", finish of pending detaches "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.recovery().status()).toList()
					+ ", archive "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.archive().status()).toList() + ", drop "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.drop().status()).toList()
					+ (result.recordFailed() ? ", the end of the run could not be recorded" : "") + "; see "
					+ runRecordDirectory);
		}
	}

	/**
	 * @return the partition expiry actions allowed by the operations
	 */
	static Set<PartitionExpiry.Action> expiryActions(final Set<MaintenanceOperation> operations) {
		final Set<PartitionExpiry.Action> actions = EnumSet.noneOf(PartitionExpiry.Action.class);
		for (final MaintenanceOperation operation : operations) {
			switch (operation) {
			case PARTITION_DETACH -> actions.add(PartitionExpiry.Action.DETACH);
			case PARTITION_FINALIZE -> actions.add(PartitionExpiry.Action.FINALIZE);
			case PARTITION_DROP -> actions.add(PartitionExpiry.Action.DROP_PARTITION);
			case PARTITION_MOVE -> actions.add(PartitionExpiry.Action.MOVE);
			case DETACHED_TABLE_ARCHIVE -> actions.add(PartitionExpiry.Action.ARCHIVE);
			case DETACHED_TABLE_DROP -> actions.add(PartitionExpiry.Action.DROP);
			case PARTITION_DEFAULT_ROW_MOVE -> {
				// not an expiry action
			}
			}
		}
		return actions;
	}

	/**
	 * Gives the connection back and closes the data source when asked. A connection
	 * the apply discarded is not touched: it is closed already, or it may hold an
	 * open transaction that closing could commit. A failure to give the connection
	 * back is a warning; it does not hide the result.
	 */
	private void release(final DataSource dataSource, final Connection connection) {
		final boolean discarded = partitionResult != null
				&& partitionResult.connectionState() != PartitionApplyResult.ConnectionState.OPEN;
		if (connection != null && !discarded) {
			try {
				connection.close();
			} catch (final SQLException | RuntimeException e) {
				warn("The connection could not be closed: " + e.getMessage());
			}
		}
		if (partitionResult != null && partitionResult.connectionState() == PartitionApplyResult.ConnectionState.DISCARDED) {
			warn("The connection was discarded but could not be shown to be closed; it was left as it is");
		}
		if (isCloseDataSource()) {
			try {
				getReleaseConnectionAndCloseDataSourceHandler().accept(dataSource, null);
			} catch (final SQLException | RuntimeException e) {
				warn("The data source could not be closed: " + e.getMessage());
			}
		}
	}

	/**
	 * @return directory of the records: the one set, or
	 *         {@code <baseDirectory>/maintenance/runs}
	 */
	public File runDirectory() {
		return MaintenanceRunDirectory.resolve(runDirectory, baseDirectory, policyFile);
	}

	private static void retirement(final StringBuilder builder, final String kind, final PartitionExpiryResult retire) {
		if (retire.status() == PartitionExpiryResult.Status.NONE) {
			return;
		}
		builder.append("  ").append(kind).append(" [").append(retire.status()).append(']');
		if (retire.failureKind() != null) {
			builder.append(' ').append(retire.failureKind());
		}
		if (retire.sqlState() != null) {
			builder.append(" SQLSTATE ").append(retire.sqlState());
		}
		if (retire.message() != null) {
			builder.append(": ").append(retire.message());
		}
		builder.append('\n');
		retire.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
		if (retire.deferredByLimit() > 0) {
			builder.append("  detached tables left for later runs (").append(kind).append("): ")
					.append(retire.deferredByLimit()).append('\n');
		}
	}

	private static String summary(final PartitionApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Partition maintenance run ").append(result.run().runId()).append(" at ")
				.append(result.run().baseTime()).append('\n');
		for (final PartitionParentApplyResult table : result.results()) {
			builder.append('[').append(table.status()).append("] ").append(table.policyId());
			if (table.tableName() != null) {
				builder.append(" (").append(table.schemaName()).append('.').append(table.tableName()).append(')');
			}
			if (table.failureKind() != null) {
				builder.append(' ').append(table.failureKind());
			}
			if (table.sqlState() != null) {
				builder.append(" SQLSTATE ").append(table.sqlState());
			}
			if (table.message() != null) {
				builder.append(": ").append(table.message());
			}
			if (table.recordFailed()) {
				builder.append(" (the result could not be recorded)");
			}
			builder.append('\n');
			table.movedRows().forEach((partition, rows) -> builder.append("  moved ").append(rows)
					.append(" rows from the default partition into ").append(partition).append('\n'));
			final PartitionExpiryResult recovery = table.recovery();
			if (recovery.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  finish of a pending detach [").append(recovery.status()).append(']');
				if (recovery.message() != null) {
					builder.append(": ").append(recovery.message());
				}
				builder.append('\n');
				recovery.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			table.executedSql().forEach(sql -> builder.append("  ").append(sql).append('\n'));
			final PartitionExpiryResult expiry = table.expiry();
			if (expiry.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  expiry [").append(expiry.status()).append(']');
				if (expiry.failureKind() != null) {
					builder.append(' ').append(expiry.failureKind());
				}
				if (expiry.sqlState() != null) {
					builder.append(" SQLSTATE ").append(expiry.sqlState());
				}
				if (expiry.message() != null) {
					builder.append(": ").append(expiry.message());
				}
				builder.append('\n');
				expiry.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			if (expiry.deferredByLimit() > 0) {
				builder.append("  expired partitions left for later runs: ").append(expiry.deferredByLimit())
						.append('\n');
			}
			retirement(builder, "archive", table.archive());
			retirement(builder, "drop", table.drop());
		}
		return builder.toString();
	}
}
