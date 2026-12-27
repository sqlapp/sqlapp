package dev.sqlapp.data.db.maintenance.purge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * One statement of row purge with its parameters in bind order. A parameter is
 * a value, {@link Marker#CUTOFF} for the effective cutoff of the run,
 * {@link Marker#JDBC_CUTOFF} for that cutoff as a {@code java.sql} value,
 * {@link EpochCutoff} for that cutoff as a number since the Unix epoch,
 * {@link TimestampCutoff} for that cutoff as the {@link java.sql.Timestamp} of
 * its instant, or
 * {@link Marker#LIMIT} for the row limit of the batch or the count.
 */
public record RowPurgeStatement(String sql, List<Object> parameters) {

	/** Parameters that the apply fills in. */
	public enum Marker {
		/** The effective cutoff. */
		CUTOFF,
		/**
		 * The effective cutoff as a {@link java.sql.Date} or
		 * {@link java.sql.Timestamp}, for a JDBC driver that does not bind
		 * {@code java.time} values, such as jTDS. A cutoff with a time zone is
		 * refused, because these values have none.
		 */
		JDBC_CUTOFF,
		/** The row limit. */
		LIMIT
	}

	/**
	 * The effective cutoff as whole units since the Unix epoch, rounded down, for
	 * a column that stores an instant as a number, such as SQLite with Unix
	 * seconds or epoch milliseconds. A local date or date-time cutoff is taken in
	 * {@code zone}, the time zone of the policy; a date at its start.
	 *
	 * @param zone           time zone of a local cutoff
	 * @param unitsPerSecond {@code 1} for seconds, {@code 1000} for milliseconds
	 */
	public record EpochCutoff(ZoneId zone, long unitsPerSecond) {
		public EpochCutoff {
			Objects.requireNonNull(zone, "zone");
			if (unitsPerSecond != 1 && unitsPerSecond != 1000) {
				throw new IllegalArgumentException("unitsPerSecond must be 1 or 1000: " + unitsPerSecond);
			}
		}

		/** @return the cutoff in units since the epoch */
		public long value(RowPurgeCutoff cutoff) {
			Instant instant = instant(cutoff, zone);
			return unitsPerSecond == 1 ? instant.getEpochSecond()
					: Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1000L), instant.getNano() / 1_000_000);
		}
	}

	/**
	 * The effective cutoff as the {@link java.sql.Timestamp} of its instant, for a
	 * column that stores an instant as milliseconds since the epoch, such as a
	 * {@code DATE} or {@code TIMESTAMP} of Apache Phoenix. A local date or
	 * date-time cutoff is taken in {@code zone}, the time zone of the policy; a
	 * date at its start. Unlike {@link Marker#JDBC_CUTOFF}, the value does not
	 * depend on the time zone of the JVM.
	 *
	 * @param zone time zone of a local cutoff
	 */
	public record TimestampCutoff(ZoneId zone) {
		public TimestampCutoff {
			Objects.requireNonNull(zone, "zone");
		}

		/** @return the instant of the cutoff */
		public java.sql.Timestamp value(RowPurgeCutoff cutoff) {
			return java.sql.Timestamp.from(instant(cutoff, zone));
		}
	}

	private static Instant instant(RowPurgeCutoff cutoff, ZoneId zone) {
		return switch (cutoff.value()) {
		case LocalDate date -> date.atStartOfDay(zone).toInstant();
		case LocalDateTime dateTime -> dateTime.atZone(zone).toInstant();
		case OffsetDateTime dateTime -> dateTime.toInstant();
		default -> throw new IllegalArgumentException("Not a date or time cutoff: " + cutoff.value());
		};
	}

	public RowPurgeStatement {
		Objects.requireNonNull(sql, "sql");
		parameters = List.copyOf(parameters);
	}

	/**
	 * The predicate of a plan, without a table alias: the expiry column before the
	 * cutoff and every filter, joined with {@code AND}.
	 *
	 * @param plan  plan with a target
	 * @param quote quotes one identifier
	 * @return the predicate
	 */
	public static RowPurgeStatement predicate(RowPurgePlan plan, UnaryOperator<String> quote) {
		return predicate(plan, name -> quote.apply(name), "");
	}

	/**
	 * The predicate of a plan, with each column qualified by {@code alias}.
	 *
	 * @param plan  plan with a target
	 * @param quote quotes one identifier
	 * @param alias alias and dot, such as {@code "d."}, or empty
	 * @return the predicate
	 */
	public static RowPurgeStatement predicate(RowPurgePlan plan, UnaryOperator<String> quote, String alias) {
		Objects.requireNonNull(plan.target(), "plan target");
		StringBuilder sql = new StringBuilder();
		List<Object> parameters = new ArrayList<>();
		sql.append(alias).append(quote.apply(plan.target().expiryColumn())).append(" < ?");
		parameters.add(Marker.CUTOFF);
		for (RowPurgeResolvedFilter filter : plan.filters()) {
			String column = alias + quote.apply(filter.column());
			sql.append(" AND ");
			switch (filter.operator()) {
			case EQUALS -> sql.append(column).append(" = ?");
			case NOT_EQUALS -> sql.append(column).append(" <> ?");
			case IN -> {
				sql.append(column).append(" IN (");
				for (int i = 0; i < filter.values().size(); i++) {
					sql.append(i == 0 ? "?" : ", ?");
				}
				sql.append(')');
			}
			case IS_NULL -> sql.append(column).append(" IS NULL");
			case IS_NOT_NULL -> sql.append(column).append(" IS NOT NULL");
			}
			parameters.addAll(filter.values());
		}
		return new RowPurgeStatement(sql.toString(), parameters);
	}

	/**
	 * @return the parameters of both statements, this one first
	 */
	public List<Object> concat(RowPurgeStatement other) {
		List<Object> all = new ArrayList<>(parameters);
		all.addAll(other.parameters);
		return all;
	}
}
