/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Cancellable RGZPFM for one permanent, unpartitioned SQL table member. */
public class Db2IOptimizeTableFactory extends AbstractOptimizeTableFactory<Db2SqlBuilder> {
	private boolean allowRead;

	/** Exclusive lock by default; true requests the native exclusive-allow-read lock. */
	public boolean isAllowRead() {
		return allowRead;
	}

	public void setAllowRead(boolean value) {
		allowRead = value;
	}

	@Override
	protected void addTableCommand(Table table, Db2SqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("RGZPFM requires a table name.");
		if (table.getPartitioning() != null)
			throw new IllegalArgumentException("RGZPFM supports only an unpartitioned SQL table.");
		builder._add("""
				BEGIN NOT ATOMIC
				 DECLARE SQLAPP_LIB VARCHAR(10);
				 DECLARE SQLAPP_FILE VARCHAR(10);
				 DECLARE SQLAPP_MEMBER VARCHAR(10);
				 DECLARE SQLAPP_COUNT INTEGER;
				 SELECT MIN(TRIM(t.SYSTEM_TABLE_SCHEMA)), MIN(TRIM(t.SYSTEM_TABLE_NAME)),
				        MIN(TRIM(p.SYSTEM_TABLE_MEMBER)), COUNT(*)
				 INTO SQLAPP_LIB, SQLAPP_FILE, SQLAPP_MEMBER, SQLAPP_COUNT
				 FROM QSYS2.SYSTABLES t JOIN QSYS2.SYSPARTITIONSTAT p
				 ON p.TABLE_SCHEMA=t.TABLE_SCHEMA AND p.TABLE_NAME=t.TABLE_NAME
				 WHERE t.TABLE_TYPE='T' AND t.PARTITION_TABLE='NO' AND t.TABLE_SCHEMA=
				""");
		if (getOptions().isDecorateSchemaName() && table.getSchemaName() != null) {
			if (table.getSchemaName().isBlank())
				throw new IllegalArgumentException("RGZPFM schema must not be blank.");
			builder.sqlChar(table.getSchemaName());
		} else {
			builder._add("CURRENT SCHEMA");
		}
		builder._add(" AND t.TABLE_NAME=").sqlChar(table.getName());
		if (table.getCatalogName() != null && !table.getCatalogName().isBlank())
			builder._add(" AND CURRENT SERVER=").sqlChar(table.getCatalogName());
		builder._add("""
				;
				 IF SQLAPP_COUNT <> 1 THEN
				  SIGNAL SQLSTATE '75000' SET MESSAGE_TEXT='RGZPFM requires one permanent, unpartitioned SQL table member';
				 END IF;
				 IF SQLAPP_LIB IS NULL OR SQLAPP_FILE IS NULL OR SQLAPP_MEMBER IS NULL
				 OR NOT REGEXP_LIKE(SQLAPP_LIB, '^[A-Z#$@][A-Z0-9_#$@]{0,9}$')
				 OR NOT REGEXP_LIKE(SQLAPP_FILE, '^[A-Z#$@][A-Z0-9_#$@]{0,9}$')
				 OR NOT REGEXP_LIKE(SQLAPP_MEMBER, '^[A-Z#$@][A-Z0-9_#$@]{0,9}$') THEN
				  SIGNAL SQLSTATE '75000' SET MESSAGE_TEXT='RGZPFM requires regular system library, file and member names';
				 END IF;
				 CALL QSYS2.QCMDEXC('RGZPFM FILE(' || SQLAPP_LIB || '/' || SQLAPP_FILE
				 || ') MBR(' || SQLAPP_MEMBER || ') KEYFILE(*NONE) RBDACCPTH(*YES) ALWCANCEL(*YES) LOCK(
				""".stripTrailing());
		builder._add(allowRead ? "*EXCLRD" : "*EXCL")._add(")');\nEND");
	}
}
