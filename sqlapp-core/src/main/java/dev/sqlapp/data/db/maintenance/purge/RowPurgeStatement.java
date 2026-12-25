package dev.sqlapp.data.db.maintenance.purge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * One statement of row purge with its parameters in bind order. A parameter is a
 * value, {@link Marker#CUTOFF} for the effective cutoff of the run, or
 * {@link Marker#LIMIT} for the row limit of the batch or the count.
 */
public record RowPurgeStatement(String sql, List<Object> parameters) {

	/** Parameters that the apply fills in. */
	public enum Marker {
		/** The effective cutoff. */
		CUTOFF,
		/** The row limit. */
		LIMIT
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
