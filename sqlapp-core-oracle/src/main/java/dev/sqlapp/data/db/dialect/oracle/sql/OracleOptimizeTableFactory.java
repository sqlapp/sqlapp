/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Online segment shrink from Oracle 10g: {@code ALTER TABLE ... SHRINK SPACE}. It
 * compacts the rows, lowers the high water mark and keeps the indexes usable.
 */
public class OracleOptimizeTableFactory extends AbstractOptimizeTableFactory<OracleSqlBuilder> {
	private boolean cascade = true;
	private boolean compactOnly;
	private boolean temporaryRowMovement;

	/** Also shrinks the indexes of the table; true by default. */
	public boolean isCascade() {
		return cascade;
	}

	public void setCascade(boolean value) {
		cascade = value;
	}

	/**
	 * Only compacts the rows; a later shrink releases the space. This leaves out the
	 * short exclusive lock at the end. False by default.
	 */
	public boolean isCompactOnly() {
		return compactOnly;
	}

	public void setCompactOnly(boolean value) {
		compactOnly = value;
	}

	/**
	 * Enables row movement before the shrink and disables it afterwards, for a table
	 * that has it disabled, which is the default of Oracle and fails with ORA-10636.
	 * False by default, because both statements invalidate cursors, and a table that
	 * has row movement enabled would lose it.
	 */
	public boolean isTemporaryRowMovement() {
		return temporaryRowMovement;
	}

	public void setTemporaryRowMovement(boolean value) {
		temporaryRowMovement = value;
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (!temporaryRowMovement) {
			return super.createSql(table);
		}
		List<SqlOperation> result = new ArrayList<>();
		for (String action : List.of("ENABLE ROW MOVEMENT", shrink(), "DISABLE ROW MOVEMENT")) {
			OracleSqlBuilder builder = createSqlBuilder();
			addAlter(table, builder, action);
			addSql(result, builder, SqlType.OPTIMIZE, table);
		}
		return result;
	}

	@Override
	protected void addTableCommand(Table table, OracleSqlBuilder builder) {
		addAlter(table, builder, shrink());
	}

	private String shrink() {
		return "SHRINK SPACE" + (compactOnly ? " COMPACT" : "") + (cascade ? " CASCADE" : "");
	}

	private void addAlter(Table table, OracleSqlBuilder builder, String action) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("SHRINK SPACE requires a table name.");
		}
		builder.setForceQuoteNames(true);
		builder._add("ALTER TABLE ").name(table, getOptions().isDecorateSchemaName())._add(" ")._add(action);
	}
}
