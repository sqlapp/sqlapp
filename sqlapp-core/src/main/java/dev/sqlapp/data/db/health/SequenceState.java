/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * State of a sequence or identity column, as read from the catalog.
 *
 * @param target         the sequence, or the column of an identity without a
 *                       sequence of its own
 * @param start          start value
 * @param min            lowest value of the generator
 * @param max            highest value of the generator
 * @param increment      increment, not zero
 * @param cycle          whether the generator wraps
 * @param next           next value to be issued, beyond the limit when no value
 *                       is left; {@code null} when it could not be read
 * @param unreadReason   why {@code next} could not be read, or {@code null}
 * @param columns        known columns filled by the sequence; empty for an
 *                       identity column, whose range is {@code min} and
 *                       {@code max}
 * @param identityColumn whether the target is an identity column
 */
public record SequenceState(DiagnosticTarget target, BigDecimal start, BigDecimal min, BigDecimal max,
		BigDecimal increment, boolean cycle, BigDecimal next, String unreadReason, List<ColumnRange> columns,
		boolean identityColumn) {

	public SequenceState {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(start, "start");
		Objects.requireNonNull(min, "min");
		Objects.requireNonNull(max, "max");
		Objects.requireNonNull(increment, "increment");
		if (increment.signum() == 0) {
			throw new IllegalArgumentException("Increment must not be zero: " + target.displayName());
		}
		if ((next == null) != (unreadReason != null)) {
			throw new IllegalArgumentException("Either next or unreadReason is required: " + target.displayName());
		}
		columns = List.copyOf(columns);
	}
}
