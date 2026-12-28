package dev.sqlapp.data.db.maintenance.purge;

/** Local reference boundary used before subtracting row retention. */
public enum BoundaryAlignment {
	DAY_START, HOUR_START, EXACT;

	static BoundaryAlignment defaultFor(RowPurgeRetention retention) {
		return retention.unit() == RowPurgeRetention.Unit.HOUR ? HOUR_START : DAY_START;
	}

	void validate(RowPurgeRetention retention) {
		if (this == DAY_START && retention.unit() == RowPurgeRetention.Unit.HOUR
				|| this == HOUR_START && (retention.unit() == RowPurgeRetention.Unit.MONTH
						|| retention.unit() == RowPurgeRetention.Unit.YEAR)) {
			throw new IllegalArgumentException(
					"boundaryAlignment: UNSUPPORTED_ALIGNMENT: " + this + " with retention " + retention.unit());
		}
	}
}
