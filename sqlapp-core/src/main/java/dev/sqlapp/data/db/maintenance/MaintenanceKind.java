package dev.sqlapp.data.db.maintenance;

import java.util.Locale;

/**
 * A kind of database maintenance, with the name of its section in the
 * maintenance policy file. One apply runs the kinds in the order of this enum.
 */
public enum MaintenanceKind {

	/** Partition DDL: create, detach, archive, drop and default-row moves. */
	PARTITIONS("partitions", true),
	/** Chunked deletion of expired rows. */
	ROW_PURGE("rowPurge", false),
	/** {@code REORGANIZE} or {@code REBUILD} of fragmented indexes. */
	INDEXES("indexes", false),
	/** Update of statistics with many modifications. */
	STATISTICS("statistics", false),
	/** Deletion of old run records. */
	HOUSEKEEPING("housekeeping", false);

	private final String sectionName;

	private final boolean implemented;

	MaintenanceKind(String sectionName, boolean implemented) {
		this.sectionName = sectionName;
		this.implemented = implemented;
	}

	/**
	 * @return the name of the section in the policy file and in the plan, such as
	 *         {@code partitions}
	 */
	public String sectionName() {
		return sectionName;
	}

	/**
	 * @return {@code false} for a kind that this version of sqlapp specifies but
	 *         cannot plan or apply yet
	 */
	public boolean isImplemented() {
		return implemented;
	}

	/**
	 * @param name section name, such as {@code rowPurge}, or the enum name, such as
	 *             {@code ROW_PURGE}
	 * @return the kind
	 * @throws IllegalArgumentException when no kind has the name
	 */
	public static MaintenanceKind of(String name) {
		if (name != null) {
			String trimmed = name.trim();
			for (MaintenanceKind kind : values()) {
				if (kind.sectionName.equals(trimmed) || kind.name().equals(trimmed.toUpperCase(Locale.ROOT))) {
					return kind;
				}
			}
		}
		throw new IllegalArgumentException("Unknown maintenance kind: " + name + "; use one of partitions, "
				+ "rowPurge, indexes, statistics or housekeeping");
	}
}
