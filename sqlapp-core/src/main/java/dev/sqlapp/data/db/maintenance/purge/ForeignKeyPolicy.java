package dev.sqlapp.data.db.maintenance.purge;

/** Treatment of incoming foreign keys when planning row deletion. */
public enum ForeignKeyPolicy {
	DENY, ALLOW_RESTRICT, ALLOW_CASCADE
}
