/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.snapshot.AbstractStagingMigrationSnapshotExecutor;

/** Firebird SCD2 flow through a global temporary table, which is dropped afterwards. */
public final class FirebirdSetBasedMigrationSnapshotExecutor extends AbstractStagingMigrationSnapshotExecutor {
	public FirebirdSetBasedMigrationSnapshotExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	/** Names of Firebird 3.0 have at most 31 bytes. */
	@Override
	protected String stageName() {
		return super.stageName().substring(0, 31);
	}

	/** Firebird has no CREATE TABLE AS. */
	@Override
	protected String createStageSql(final String stage, final Table table, final List<String> columns) {
		return "CREATE GLOBAL TEMPORARY TABLE " + stage + " ("
				+ columns.stream().map(name -> dialect.quote(name) + " "
						+ dialect.createSqlBuilder().addTypeDefinition(table.getColumns().get(name)).toString().strip())
						.collect(Collectors.joining(", "))
				+ ")";
	}

	@Override
	protected String createStageSql(final String stage, final String target, final List<String> columns) {
		throw new UnsupportedOperationException("The stage needs the column types of the model");
	}

	/** A table can be used only after the transaction that created it. */
	@Override
	protected boolean commitsStage() {
		return true;
	}

	/** Firebird cannot tell the type of a parameter in a select list. */
	@Override
	protected String parameter(final Table table, final String column) {
		return "CAST(? AS TYPE OF COLUMN " + targetName(table) + "." + dialect.quote(column) + ")";
	}

	@Override
	protected String updateTarget(final String target) {
		return "UPDATE " + target + " t";
	}

	@Override
	protected String cleanupStageSql(final String stage) {
		return "DROP TABLE " + stage;
	}
}
