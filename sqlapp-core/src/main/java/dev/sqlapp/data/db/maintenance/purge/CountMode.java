package dev.sqlapp.data.db.maintenance.purge;

/** How planning estimates the rows a policy would delete. */
public enum CountMode {
	/** Counts at most {@code maxRowsPerRun + 1} rows. */
	BOUNDED,
	/** Counts every matching row. */
	EXACT,
	/** Does not count. */
	NONE
}
