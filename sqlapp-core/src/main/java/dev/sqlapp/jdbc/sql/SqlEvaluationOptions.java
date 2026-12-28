/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.util.eval.CachedEvaluator;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

/**
 * Immutable evaluation options passed when evaluating a parsed
 * {@link dev.sqlapp.jdbc.sql.node.SqlNode}. Because these options are supplied
 * at evaluation time rather than stored on nodes, one parsed template can be
 * safely shared across threads, dialects and include registries.
 */
public final class SqlEvaluationOptions {

	private static final SqlEvaluationOptions DEFAULT = new SqlEvaluationOptions(null, null,
			CachedMvelEvaluator.getInstance());

	private final Dialect dialect;
	private final SqlRegistry sqlRegistry;
	private final CachedEvaluator evaluator;

	private SqlEvaluationOptions(final Dialect dialect, final SqlRegistry sqlRegistry,
			final CachedEvaluator evaluator) {
		this.dialect = dialect;
		this.sqlRegistry = sqlRegistry;
		this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
	}

	public static SqlEvaluationOptions defaults() {
		return DEFAULT;
	}

	public static SqlEvaluationOptions of(final Dialect dialect) {
		if (dialect == null) {
			return DEFAULT;
		}
		return new SqlEvaluationOptions(dialect, null, CachedMvelEvaluator.getInstance());
	}

	public static SqlEvaluationOptions of(final Dialect dialect, final SqlRegistry sqlRegistry) {
		if (dialect == null && sqlRegistry == null) {
			return DEFAULT;
		}
		return new SqlEvaluationOptions(dialect, sqlRegistry, CachedMvelEvaluator.getInstance());
	}

	public static SqlEvaluationOptions of(final Dialect dialect, final SqlRegistry sqlRegistry,
			final CachedEvaluator evaluator) {
		final CachedEvaluator resolved = evaluator != null ? evaluator : CachedMvelEvaluator.getInstance();
		if (dialect == null && sqlRegistry == null && resolved == CachedMvelEvaluator.getInstance()) {
			return DEFAULT;
		}
		return new SqlEvaluationOptions(dialect, sqlRegistry, resolved);
	}

	public Dialect getDialect() {
		return dialect;
	}

	public SqlRegistry getSqlRegistry() {
		return sqlRegistry;
	}

	public CachedEvaluator getEvaluator() {
		return evaluator;
	}

	/**
	 * Fills the dialect, include registry and evaluator that these options leave
	 * unset from {@code fallback}.
	 */
	public SqlEvaluationOptions orElse(final SqlEvaluationOptions fallback) {
		if (fallback == null || fallback == DEFAULT || fallback == this) {
			return this;
		}
		if (this == DEFAULT) {
			return fallback;
		}
		return of(dialect != null ? dialect : fallback.dialect, sqlRegistry != null ? sqlRegistry : fallback.sqlRegistry,
				evaluator != CachedMvelEvaluator.getInstance() ? evaluator : fallback.evaluator);
	}
}
