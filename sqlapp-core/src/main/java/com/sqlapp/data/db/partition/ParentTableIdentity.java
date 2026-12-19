package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A partitioned table as found in the database.
 *
 * @param id         numeric identifier of the table in the database (PostgreSQL
 *                   OID, Vertica table_id, or {@code 0} when the database uses
 *                   {@code uid})
 * @param schemaName schema name
 * @param tableName  table name
 * @param uid        optional string identifier (such as ClickHouse
 *                   {@code system.tables.uuid}), or {@code null}
 */
public record ParentTableIdentity(long id, String schemaName, String tableName, String uid) {

	public ParentTableIdentity {
		Objects.requireNonNull(tableName, "tableName");
		if (uid != null && uid.isBlank()) {
			uid = null;
		}
	}

	public ParentTableIdentity(long id, String schemaName, String tableName) {
		this(id, schemaName, tableName, null);
	}

	/**
	 * @return {@code true} when both identities refer to the same physical table
	 */
	public boolean isSameTable(ParentTableIdentity other) {
		return other != null && id == other.id && Objects.equals(uid, other.uid);
	}
}
