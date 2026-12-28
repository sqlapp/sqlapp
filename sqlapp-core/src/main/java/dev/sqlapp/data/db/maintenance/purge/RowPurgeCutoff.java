package dev.sqlapp.data.db.maintenance.purge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/**
 * Typed exclusive upper bound of a purge predicate. Computation uses local
 * calendar arithmetic, including hours, and second precision. Zoned boundaries
 * must have exactly one offset; gaps and overlaps are never adjusted silently.
 */
public record RowPurgeCutoff(DataType dataType, Object value) {

	public RowPurgeCutoff {
		Objects.requireNonNull(dataType, "dataType");
		Class<?> type = valueType(dataType);
		if (!type.isInstance(value)) {
			throw new IllegalArgumentException("cutoff: " + dataType + " requires " + type.getSimpleName());
		}
	}

	/**
	 * Computes a bound using the expiry column's Schema type; performs no JDBC
	 * access.
	 */
	public static RowPurgeCutoff compute(RowPurgePolicy policy, Column column, Instant baseTime) {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(column, "column");
		Objects.requireNonNull(baseTime, "baseTime");
		DataType type = Objects.requireNonNull(column.getDataType(), "column dataType");
		valueType(type);
		if (type == DataType.DATE && policy.boundaryAlignment() != BoundaryAlignment.DAY_START) {
			throw new RowPurgeValidationException(RowPurgePlanIssue.Code.UNSUPPORTED_ALIGNMENT,
					"DATE requires DAY_START");
		}
		LocalDateTime reference = LocalDateTime.ofInstant(baseTime, policy.timeZone());
		reference = switch (policy.boundaryAlignment()) {
		case DAY_START -> reference.toLocalDate().atStartOfDay();
		case HOUR_START -> reference.truncatedTo(ChronoUnit.HOURS);
		case EXACT -> reference.truncatedTo(ChronoUnit.SECONDS);
		};
		if (type == DataType.TIMESTAMP_WITH_TIMEZONE) {
			uniqueOffset(reference, policy.timeZone());
		}
		LocalDateTime cutoff = policy.retention().subtractFrom(reference);
		Object value = switch (type) {
		case DATE -> cutoff.toLocalDate();
		case TIMESTAMP_WITH_TIMEZONE -> cutoff.atOffset(uniqueOffset(cutoff, policy.timeZone()));
		default -> cutoff;
		};
		return new RowPurgeCutoff(type, value);
	}

	/**
	 * Returns the approved (narrower) bound, or this live bound without approval.
	 * Zoned values compare by instant, not by their formatted offset. This does not
	 * replace database, policy, state, action, or live-clock validation.
	 */
	public RowPurgeCutoff effectiveWithApproval(RowPurgeCutoff approved) {
		if (approved == null) {
			return this;
		}
		if (dataType != approved.dataType) {
			throw new IllegalArgumentException("INCOMPATIBLE_CUTOFF: column types differ");
		}
		int comparison = switch (dataType) {
		case DATE -> ((LocalDate) approved.value).compareTo((LocalDate) value);
		case TIMESTAMP_WITH_TIMEZONE ->
			((OffsetDateTime) approved.value).toInstant().compareTo(((OffsetDateTime) value).toInstant());
		default -> ((LocalDateTime) approved.value).compareTo((LocalDateTime) value);
		};
		if (comparison > 0) {
			throw new IllegalArgumentException("APPROVED_CUTOFF_IN_FUTURE: approval exceeds the live cutoff");
		}
		return approved;
	}

	private static Class<?> valueType(DataType type) {
		return switch (type) {
		case DATE -> LocalDate.class;
		case DATETIME, SMALLDATETIME, TIMESTAMP -> LocalDateTime.class;
		case TIMESTAMP_WITH_TIMEZONE -> OffsetDateTime.class;
		default -> throw new RowPurgeValidationException(RowPurgePlanIssue.Code.UNSUPPORTED_COLUMN_TYPE, type.name());
		};
	}

	private static ZoneOffset uniqueOffset(LocalDateTime value, ZoneId zone) {
		List<ZoneOffset> offsets = zone.getRules().getValidOffsets(value);
		if (offsets.size() != 1) {
			throw new RowPurgeValidationException(RowPurgePlanIssue.Code.LOCAL_TIME_NOT_UNIQUE, value + " in " + zone);
		}
		return offsets.get(0);
	}
}
