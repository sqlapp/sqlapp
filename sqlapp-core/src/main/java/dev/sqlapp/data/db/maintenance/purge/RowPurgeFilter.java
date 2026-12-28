package dev.sqlapp.data.db.maintenance.purge;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Objects;

/**
 * One structured predicate. Values are immutable, unconverted scalars; the
 * planner must validate and convert them using the target Schema column.
 */
public record RowPurgeFilter(String column, Operator operator, List<Object> values) {

	public enum Operator {
		EQUALS, NOT_EQUALS, IN, IS_NULL, IS_NOT_NULL;

		boolean acceptsValueCount(int count) {
			return switch (this) {
			case EQUALS, NOT_EQUALS -> count == 1;
			case IN -> count >= 1 && count <= 100;
			case IS_NULL, IS_NOT_NULL -> count == 0;
			};
		}
	}

	public RowPurgeFilter {
		if (column == null || column.isBlank()) {
			throw new IllegalArgumentException("column: a filter column is required");
		}
		Objects.requireNonNull(operator, "filter operator");
		Objects.requireNonNull(values, "filter values");
		int count = values.size();
		if (!operator.acceptsValueCount(count)) {
			throw new IllegalArgumentException("filter: invalid number of values for " + operator + ": " + count);
		}
		for (Object value : values) {
			if (!isScalar(value)) {
				throw new IllegalArgumentException("filter: a non-null finite scalar is required: " + value);
			}
		}
		values = List.copyOf(values);
	}

	static boolean isScalar(Object value) {
		return value instanceof String || value instanceof Boolean || value instanceof BigInteger
				|| value instanceof BigDecimal || value instanceof Byte || value instanceof Short
				|| value instanceof Integer || value instanceof Long
				|| value instanceof Float number && Float.isFinite(number)
				|| value instanceof Double number && Double.isFinite(number);
	}
}
