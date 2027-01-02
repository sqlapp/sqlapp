/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.time.LocalDateTime;
import java.util.function.Function;

import dev.sqlapp.data.schemas.properties.StatisticsProperty;

/**
 * Observed values of an object, such as its size. Values shared by databases have
 * typed accessors; database-specific values stay available by key. All sizes are
 * bytes. Row counts come from the catalog and are estimates on most databases. A
 * value that the database does not report is null. Statistics do not take part in
 * the default schema comparison.
 */
public final class ObjectStatistics extends DbInfo {

	/** @return number of rows, or null when not known */
	public Long getRowCount() {
		return Statistics.ROWS.getValue(this);
	}

	public ObjectStatistics setRowCount(final Long value) {
		return set(Statistics.ROWS, value);
	}

	/**
	 * @return bytes used by the object itself: the rows of a table or partition
	 *         without its indexes, or the entries of an index. Calculated from the
	 *         row count and the average row length when only these are known; null
	 *         when not known
	 */
	public Long getDataBytes() {
		return Statistics.DATA_LENGTH.getValue(this);
	}

	public ObjectStatistics setDataBytes(final Long value) {
		return set(Statistics.DATA_LENGTH, value);
	}

	/** @return bytes used by all indexes of a table or partition, or null */
	public Long getIndexBytes() {
		return Statistics.INDEX_LENGTH.getValue(this);
	}

	public ObjectStatistics setIndexBytes(final Long value) {
		return set(Statistics.INDEX_LENGTH, value);
	}

	/** @return bytes used by LOB data of a table or partition, or null */
	public Long getLobBytes() {
		return Statistics.LOB_LENGTH.getValue(this);
	}

	public ObjectStatistics setLobBytes(final Long value) {
		return set(Statistics.LOB_LENGTH, value);
	}

	/** @return bytes reserved for the object including unused space, or null */
	public Long getAllocatedBytes() {
		return Statistics.ALLOCATED_LENGTH.getValue(this);
	}

	public ObjectStatistics setAllocatedBytes(final Long value) {
		return set(Statistics.ALLOCATED_LENGTH, value);
	}

	/** @return logical fragmentation percentage (0 to 100), or null when not known */
	public Double getFragmentationPercent() {
		return Statistics.FRAGMENTATION.getValue(this);
	}

	public ObjectStatistics setFragmentationPercent(final Double value) {
		return set(Statistics.FRAGMENTATION, value);
	}

	/** @return average bytes of a row, or null when not known */
	public Long getAverageRowBytes() {
		return Statistics.AVG_ROW_LENGTH.getValue(this);
	}

	public ObjectStatistics setAverageRowBytes(final Long value) {
		return set(Statistics.AVG_ROW_LENGTH, value);
	}

	/**
	 * @return time at which the database collected the statistics, in the time zone
	 *         of the database, or null when not known
	 */
	public LocalDateTime getCollectedAt() {
		return Statistics.COLLECTED_AT.getValue(this);
	}

	public ObjectStatistics setCollectedAt(final LocalDateTime value) {
		return set(Statistics.COLLECTED_AT, value);
	}

	private ObjectStatistics set(final Statistics key, final Object value) {
		if (value == null) {
			remove(key.toString());
		} else {
			put(key.toString(), value);
		}
		return this;
	}

	/**
	 * Row count of a table including its partitions. Some databases record the rows
	 * of a partitioned table for its partitions only.
	 *
	 * @return number of rows, or null when not known
	 */
	public static Long totalRowCount(final Table table) {
		return total(table, ObjectStatistics::getRowCount);
	}

	/**
	 * Data size of a table including its partitions, without indexes.
	 *
	 * @return bytes, or null when not known
	 */
	public static Long totalDataBytes(final Table table) {
		return total(table, ObjectStatistics::getDataBytes);
	}

	/**
	 * Index size of a table including its partitions.
	 *
	 * @return bytes, or null when not known
	 */
	public static Long totalIndexBytes(final Table table) {
		return total(table, ObjectStatistics::getIndexBytes);
	}

	/**
	 * Allocated size of a table including its partitions.
	 *
	 * @return bytes, or null when not known
	 */
	public static Long totalAllocatedBytes(final Table table) {
		return total(table, ObjectStatistics::getAllocatedBytes);
	}

	/**
	 * LOB size of a table including its partitions.
	 *
	 * @return bytes, or null when not known
	 */
	public static Long totalLobBytes(final Table table) {
		return total(table, ObjectStatistics::getLobBytes);
	}

	private static Long total(final Table table, final Function<ObjectStatistics, Long> getter) {
		final Long own = getter.apply(table.getStatistics());
		final Partitioning partitioning = table.getPartitioning();
		if (partitioning != null && (own == null || own <= 0)) {
			Long sum = null;
			for (final StatisticsProperty<?> partition : partitioning.getPartitions()) {
				sum = add(sum, getter.apply(partition.getStatistics()));
			}
			if (sum == null) {
				for (final Table partition : partitioning.getPartitionTables()) {
					sum = add(sum, total(partition, getter));
				}
			}
			if (sum != null) {
				return sum;
			}
		}
		return own != null && own < 0 ? null : own;
	}

	private static Long add(final Long sum, final Long value) {
		if (value == null || value < 0) {
			return sum;
		}
		return sum == null ? value : Long.valueOf(sum + value);
	}

	/** @return the value itself, or a copy when it is not an ObjectStatistics; never null */
	static ObjectStatistics of(final DbInfo value) {
		if (value instanceof ObjectStatistics) {
			return (ObjectStatistics) value;
		}
		final ObjectStatistics result = new ObjectStatistics();
		if (value != null) {
			result.putAll(value);
		}
		return result;
	}

	@Override
	public ObjectStatistics clone() {
		final ObjectStatistics clone = new ObjectStatistics();
		clone.putAll(this);
		return clone;
	}
}
