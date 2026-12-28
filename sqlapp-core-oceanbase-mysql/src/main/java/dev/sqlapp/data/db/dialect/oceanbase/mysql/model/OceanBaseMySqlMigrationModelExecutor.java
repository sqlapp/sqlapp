/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.model;

import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.model.AbstractMySqlFamilyMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/**
 * Experimental OceanBase 4.3+ MySQL-mode Transform through the MySQL-family
 * staging path.
 * <p>
 * OceanBase accepts {@code SQL SECURITY INVOKER} but records every view as
 * {@code NONE}; managed views are still identified by the ownership marker in
 * their definition.
 */
public final class OceanBaseMySqlMigrationModelExecutor extends AbstractMySqlFamilyMigrationModelExecutor {
	/**
	 * Creates the executor.
	 *
	 * @param dialect OceanBase 4.3+ MySQL-mode dialect
	 */
	public OceanBaseMySqlMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String outputCollation() {
		return "utf8mb4_0900_bin";
	}

	@Override
	protected String ownershipNamespace() {
		return "sqlapp-oceanbase-mysql";
	}

	@Override
	protected boolean supportsExecutionControl() {
		return true;
	}

	@Override
	protected List<String> executionLockTimeoutVariables() {
		return List.of("ob_trx_lock_timeout");
	}

	@Override
	protected long executionLockTimeoutValue(String variable, int timeoutSeconds) {
		return timeoutSeconds * 1_000_000L;
	}

	@Override
	protected boolean supportsStructuralRebuild() {
		return true;
	}

	@Override
	public boolean supportsTreeSteps() {
		return true;
	}

	@Override
	protected Set<String> managedViewSecurityTypes() {
		return Set.of("NONE");
	}

	/**
	 * {@code ENGINE=InnoDB} raises warning 1286 (unknown storage engine) although
	 * tables report {@code InnoDB}; the clause is omitted.
	 */
	@Override
	protected String tableEngine() {
		return null;
	}

	/**
	 * {@code SHOW FULL COLUMNS} of a view reports empty collations and can report
	 * NOT NULL where {@code INFORMATION_SCHEMA.COLUMNS} reports nullable.
	 */
	@Override
	protected boolean showColumnsDescribesViews() {
		return false;
	}

	@Override
	protected MigrationModelPublicationException publicationFailure(MigrationModelPublicationException.Outcome outcome,
			String target, Throwable cause) {
		return new OceanBaseMySqlModelPublicationException(outcome, target, cause);
	}
}
