/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Partition maintenance DDL factory for Vertica 25.1+ ({@code DROP_PARTITION}
 * and {@code MOVE}).
 * <p>
 * Both {@code DROP_PARTITIONS} and {@code MOVE_PARTITIONS_TO_TABLE} implicitly
 * commit any active transaction, so {@link #requiresNoTransaction(DetachMode)}
 * is {@code true}. Table identifiers are always double-quoted inside SQL string
 * literals so uppercase characters, dots, and embedded quotes are preserved.
 * {@code force_split} is always {@code false}.
 */
public class VerticaPartitionDdlFactory implements PartitionDdlFactory {

	private final Dialect dialect;

	public VerticaPartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.DROP_PARTITION, PartitionOperation.MOVE_PARTITION);
	}

	@Override
	public boolean usesInJvmRunLock() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		throw new IllegalArgumentException("Vertica creates partitions automatically on INSERT");
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		throw new IllegalArgumentException("Vertica does not support DETACH PARTITION; use DROP_PARTITION or MOVE");
	}

	@Override
	public List<SqlOperation> dropPartition(Table parent, Table partition) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("Vertica partition_key is required");
		}
		String keyLiteral = dialect.toStringLiteral(partition.getName());
		String sql = "SELECT DROP_PARTITIONS(" + dialect.toStringLiteral(quotedTableName(parent)) + ", " + keyLiteral
				+ ", " + keyLiteral + ", false)";
		return List.of(new SqlOperation(sql, SqlType.DROP_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> movePartition(Table parent, Table partition, Table targetTable) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("Vertica partition_key is required");
		}
		if (targetTable == null || targetTable.getName() == null || targetTable.getName().isBlank()) {
			throw new IllegalArgumentException("Vertica MOVE target table is required");
		}
		String keyLiteral = dialect.toStringLiteral(partition.getName());
		String sql = "SELECT MOVE_PARTITIONS_TO_TABLE(" + dialect.toStringLiteral(quotedTableName(parent)) + ", "
				+ keyLiteral + ", " + keyLiteral + ", " + dialect.toStringLiteral(quotedTableName(targetTable))
				+ ", false)";
		return List.of(new SqlOperation(sql, SqlType.ALTER, partition));
	}

	/**
	 * Formats {@code schema.table} with double quotes around each identifier,
	 * escaping embedded {@code "} as {@code ""}.
	 */
	public static String quotedTableName(Table table) {
		return quotedTableName(table.getSchemaName(), table.getName());
	}

	/**
	 * Formats {@code schema.table} with double quotes around each identifier,
	 * escaping embedded {@code "} as {@code ""}.
	 */
	public static String quotedTableName(String schemaName, String tableName) {
		if (schemaName != null && !schemaName.isBlank()) {
			return quoteIdentifier(schemaName) + "." + quoteIdentifier(tableName);
		}
		return quoteIdentifier(tableName);
	}

	private static String quoteIdentifier(String ident) {
		return "\"" + ident.replace("\"", "\"\"") + "\"";
	}
}
