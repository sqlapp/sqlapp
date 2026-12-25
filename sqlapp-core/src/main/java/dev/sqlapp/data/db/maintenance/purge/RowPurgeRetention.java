package dev.sqlapp.data.db.maintenance.purge;

import java.time.LocalDateTime;
import java.util.Objects;

/** Non-negative retention in exactly one local calendar unit. */
public record RowPurgeRetention(Unit unit, int amount) {

	public enum Unit {
		HOUR, DAY, MONTH, YEAR
	}

	public RowPurgeRetention {
		Objects.requireNonNull(unit, "retention unit");
		if (amount < 0) {
			throw new IllegalArgumentException("retention: amount must be 0 or more: " + amount);
		}
	}

	LocalDateTime subtractFrom(LocalDateTime reference) {
		return switch (unit) {
		case HOUR -> reference.minusHours(amount);
		case DAY -> reference.minusDays(amount);
		case MONTH -> reference.minusMonths(amount);
		case YEAR -> reference.minusYears(amount);
		};
	}
}
