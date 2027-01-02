package dev.sqlapp.data.db.maintenance;

import java.util.Objects;

/**
 * A table as found in the database by a maintenance run.
 *
 * @param id         numeric identifier of the table in the database (PostgreSQL
 *                   OID, Vertica table_id, or {@code 0} when the database uses
 *                   {@code uid})
 * @param schemaName schema name
 * @param tableName  table name
 * @param uid        optional string identifier (such as ClickHouse
 *                   {@code system.tables.uuid}), or {@code null}
 */
public record TableIdentity(long id, String schemaName, String tableName, String uid) {

	public TableIdentity {
		Objects.requireNonNull(tableName, "tableName");
		if (uid != null && uid.isBlank()) {
			uid = null;
		}
	}

	public TableIdentity(long id, String schemaName, String tableName) {
		this(id, schemaName, tableName, null);
	}

	/** @return {@code schema.table}, or the table alone for a database without schemas */
	public String qualifiedName() {
		return schemaName == null || schemaName.isEmpty() ? tableName : schemaName + "." + tableName;
	}

	/**
	 * @return {@code true} when both identities refer to the same physical table
	 */
	public boolean isSameTable(TableIdentity other) {
		return other != null && id == other.id && Objects.equals(uid, other.uid);
	}
}
