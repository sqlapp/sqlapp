package dev.sqlapp.data.db.maintenance.purge;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import dev.sqlapp.data.db.datatype.DataType;

/** Immutable metadata-converted bind values of one validated filter. */
public record RowPurgeResolvedFilter(String column, DataType dataType, RowPurgeFilter.Operator operator,
		List<Object> values) {

	public RowPurgeResolvedFilter {
		Objects.requireNonNull(column, "column");
		Objects.requireNonNull(dataType, "dataType");
		Objects.requireNonNull(operator, "operator");
		values = List.copyOf(values);
		if (!operator.acceptsValueCount(values.size())) {
			throw new IllegalArgumentException("Invalid number of resolved filter values for " + operator);
		}
		for (Object value : values) {
			if (!immutableValue(value)) {
				throw new IllegalArgumentException("Unsupported converted filter value: " + value.getClass().getName());
			}
		}
	}

	private static boolean immutableValue(Object value) {
		return RowPurgeFilter.isScalar(value) || value instanceof LocalDate || value instanceof LocalDateTime
				|| value instanceof LocalTime || value instanceof OffsetDateTime || value instanceof OffsetTime
				|| value instanceof UUID;
	}
}
