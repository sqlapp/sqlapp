package dev.sqlapp.data.db.maintenance.index;

import java.time.Instant;
import java.util.Objects;

/**
 * One index partition as the dialect measured it: the leaf level of its in-row
 * data, with the facts that decide whether and how it can be maintained. An
 * index that is not measured, such as a disabled one, has
 * {@code measured == false} and no fragmentation. Whole-table rebuild units also
 * have no measurements; their primitive fragmentation and page-count values are placeholders, valid
 * only when measured is true, and reports must emit null for unmeasured metrics.
 *
 * @param schemaName           schema of the table, or an empty string for a
 *                             database without schemas
 * @param tableName            table
 * @param tableId              object ID of the table
 * @param indexName            index, or {@code null} for a heap or whole-table unit
 * @param indexId              ID of the index in its table
 * @param kind                 kind of the index
 * @param partitionNumber      partition, from 1
 * @param partitionCount       partitions of the index
 * @param measured             whether fragmentation was measured
 * @param fragmentation        percent of logical fragmentation
 * @param pageCount            leaf pages
 * @param pageDensity          percent of page space used, or {@code null}
 *                             ({@code LIMITED} mode)
 * @param measurementRows      rows the measurement had for this partition after
 *                             normalization; more than 1 is an error
 * @param disabled             the index is disabled
 * @param hypothetical         the index is hypothetical
 * @param allowPageLocks       {@code ALLOW_PAGE_LOCKS}
 * @param memoryOptimized      the table is memory-optimized
 * @param legacyLob            the index has {@code text}, {@code ntext} or
 *                             {@code image} data, which no online rebuild
 *                             allows
 * @param maxLob               the index has {@code (max)} or {@code xml} data,
 *                             which an online rebuild allows from SQL Server
 *                             2012
 * @param resumableRestriction why the index cannot be rebuilt resumably, or
 *                             {@code null}
 * @param paused               a paused resumable rebuild of the index, or
 *                             {@code null}
 */
public record IndexMeasurement(String schemaName, String tableName, long tableId, String indexName, int indexId,
		IndexKind kind, int partitionNumber, int partitionCount, boolean measured, double fragmentation, long pageCount,
		Double pageDensity, int measurementRows, boolean disabled, boolean hypothetical, boolean allowPageLocks,
		boolean memoryOptimized, boolean legacyLob, boolean maxLob, String resumableRestriction, PausedRebuild paused) {

	public IndexMeasurement {
		Objects.requireNonNull(schemaName, "schemaName");
		Objects.requireNonNull(tableName, "tableName");
		Objects.requireNonNull(kind, "kind");
		if (partitionNumber < 1 || partitionCount < 1) {
			throw new IllegalArgumentException("partition: from 1");
		}
	}

	/** @return a copy with the paused rebuild */
	public IndexMeasurement withPaused(PausedRebuild rebuild) {
		return new IndexMeasurement(schemaName, tableName, tableId, indexName, indexId, kind, partitionNumber,
				partitionCount, measured, fragmentation, pageCount, pageDensity, measurementRows, disabled,
				hypothetical, allowPageLocks, memoryOptimized, legacyLob, maxLob, resumableRestriction, rebuild);
	}

	/** @return whether the index has more than one partition */
	public boolean partitioned() {
		return partitionCount > 1;
	}

	/** @return {@code schema.table.index}, or {@code schema.table} for a heap */
	public String target() {
		return (schemaName.isEmpty() ? "" : schemaName + ".") + tableName + (indexName == null ? "" : "." + indexName);
	}

	/**
	 * @return the key of the index partition in plans and records:
	 *         {@code schema.table.index#partition}
	 */
	public String key() {
		return target() + "#" + partitionNumber;
	}

	/** Kind of an index. */
	public enum IndexKind {
		HEAP, CLUSTERED, NONCLUSTERED, COLUMNSTORE, XML, SPATIAL, HASH, OTHER,
		/** Whole-table rebuild unit; no per-index measurements are implied. */
		TABLE
	}

	/**
	 * A paused resumable rebuild.
	 *
	 * @param startTime       when it started; with the index it identifies the
	 *                        operation
	 * @param percentComplete how far it got
	 */
	public record PausedRebuild(Instant startTime, double percentComplete) {
	}
}
