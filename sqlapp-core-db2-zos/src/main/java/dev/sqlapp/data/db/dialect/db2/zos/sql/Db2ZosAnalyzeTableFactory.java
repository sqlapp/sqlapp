/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.sql;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import dev.sqlapp.data.db.dialect.db2.common.Db2HostSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * Table and index statistics through the RUNSTATS utility. Db2 for z/OS has no SQL
 * statement for it, so the operation calls SYSPROC.DSNUTILU. Its last argument is
 * the output parameter with the return code: run the operation with
 * {@link Db2ZosUtilityExecutor}, because a {@code Statement} cannot run a CALL.
 */
public class Db2ZosAnalyzeTableFactory extends AbstractAnalyzeTableFactory<Db2HostSqlBuilder> {
	private Integer samplePercent;
	private boolean indexes = true;

	/** Null reads all rows for column statistics; otherwise 1 to 100. */
	public Integer getSamplePercent() {
		return samplePercent;
	}

	public void setSamplePercent(Integer value) {
		if (value != null && (value < 1 || value > 100)) {
			throw new IllegalArgumentException("samplePercent must be between 1 and 100.");
		}
		samplePercent = value;
	}

	/** Statistics of all indexes; true by default. */
	public boolean isIndexes() {
		return indexes;
	}

	public void setIndexes(boolean value) {
		indexes = value;
	}

	@Override
	protected void addAnalyzeTable(Table table, Db2HostSqlBuilder builder) {
		if (table == null) {
			throw new IllegalArgumentException("RUNSTATS requires a table.");
		}
		// An unqualified name would mean the user ID of the utility, not the current schema.
		String name = identifier(table.getSchemaName(), "schema") + "." + identifier(table.getName(), "table");
		builder._add("CALL SYSPROC.DSNUTILU('")._add(utilityId(name))._add("', 'NO', '");
		// The list finds the table space that contains the table.
		builder._add("LISTDEF SQLAPP INCLUDE TABLESPACES TABLE ")._add(name.replace("'", "''"));
		builder._add(" RUNSTATS TABLESPACE LIST SQLAPP TABLE(ALL)");
		if (samplePercent != null) {
			builder._add(" SAMPLE ")._add(samplePercent.toString());
		}
		if (indexes) {
			builder._add(" INDEX(ALL)");
		}
		builder._add("', ?)");
	}

	/** At most 16 characters; stable per table, so that one table is not analyzed twice at the same time. */
	private static String utilityId(String name) {
		var crc = new CRC32();
		crc.update(name.getBytes(StandardCharsets.UTF_8));
		return "SQLAPP.%08X".formatted(crc.getValue());
	}

	private static String identifier(String name, String kind) {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("RUNSTATS requires a " + kind + " name.");
		}
		if (name.chars().anyMatch(c -> "%?*\"".indexOf(c) >= 0 || Character.isISOControl(c))) {
			throw new IllegalArgumentException(
					"RUNSTATS cannot address the " + kind + " name, because LISTDEF reads %, ? and * as patterns: " + name);
		}
		return "\"" + name + "\"";
	}
}
