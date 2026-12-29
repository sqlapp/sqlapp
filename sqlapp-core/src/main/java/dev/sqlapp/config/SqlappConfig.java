/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.config;

import java.sql.Connection;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.sql.DataSource;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.sql.SqlExecutor;
import dev.sqlapp.data.db.sql.StandardOutSqlExecutor;
import dev.sqlapp.jdbc.ConnectionExceptionHandler;
import dev.sqlapp.jdbc.ReleaseConnectionAndCloseDataSourceHandler;
import dev.sqlapp.jdbc.ReleaseConnectionHandler;
import dev.sqlapp.jdbc.ReleaseConnectionOnlyHandler;
import dev.sqlapp.jdbc.RollbackExceptionHandler;
import dev.sqlapp.jdbc.function.SQLConsumer;
import dev.sqlapp.jdbc.function.SQLFunction;

/**
 * Immutable process-wide default configuration for sqlapp.
 * <p>
 * Apply application-wide customization once at startup via
 * {@link #setDefault(SqlappConfig)}, and prefer {@link #toBuilder()} when
 * changing a subset of properties. Gradle tasks and plugins must not mutate the
 * process default because a Gradle daemon is shared across builds.
 * </p>
 */
public final class SqlappConfig {

	private static final SqlappConfig BUILT_IN = new Builder().build();

	private static final AtomicReference<SqlappConfig> DEFAULT = new AtomicReference<>(BUILT_IN);

	private final Converters converters;
	private final SqlExecutor sqlExecutor;
	private final Locale locale;
	private final SQLFunction<DataSource, Connection> getConnectionHandler;
	private final ReleaseConnectionHandler releaseConnectionHandler;
	private final ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler;
	private final ConnectionExceptionHandler connectionExceptionHandler;
	private final SQLConsumer<Connection> commitHandler;
	private final SQLConsumer<Connection> lastCommitHandler;
	private final SQLConsumer<Connection> rollbackHandler;

	private SqlappConfig(final Builder builder) {
		this.converters = builder.converters;
		this.sqlExecutor = builder.sqlExecutor;
		this.locale = builder.locale;
		this.getConnectionHandler = builder.getConnectionHandler;
		this.releaseConnectionHandler = builder.releaseConnectionHandler;
		this.releaseConnectionAndCloseDataSourceHandler = builder.releaseConnectionAndCloseDataSourceHandler;
		this.connectionExceptionHandler = builder.connectionExceptionHandler;
		this.commitHandler = builder.commitHandler;
		this.lastCommitHandler = builder.lastCommitHandler;
		this.rollbackHandler = builder.rollbackHandler;
	}

	/**
	 * Returns the current process-wide configuration snapshot.
	 */
	public static SqlappConfig getDefault() {
		return DEFAULT.get();
	}

	/**
	 * Atomically replaces the process-wide configuration snapshot.
	 */
	public static void setDefault(final SqlappConfig config) {
		DEFAULT.set(Objects.requireNonNull(config, "config"));
	}

	/**
	 * Resets the process-wide configuration snapshot to built-in defaults.
	 */
	public static void resetDefault() {
		DEFAULT.set(BUILT_IN);
	}

	/**
	 * Creates a new builder initialized with built-in defaults.
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Creates a new builder initialized with all properties of this configuration.
	 */
	public Builder toBuilder() {
		return new Builder(this);
	}

	public Converters getConverters() {
		return converters;
	}

	public SqlExecutor getSqlExecutor() {
		return sqlExecutor;
	}

	/**
	 * Returns the explicitly configured locale, or {@code null} if unset.
	 */
	public Locale getLocale() {
		return locale;
	}

	/**
	 * Returns the configured locale, or {@link Locale#getDefault()} when unset.
	 */
	public Locale getEffectiveLocale() {
		return locale != null ? locale : Locale.getDefault();
	}

	public SQLFunction<DataSource, Connection> getGetConnectionHandler() {
		return getConnectionHandler;
	}

	public ReleaseConnectionHandler getReleaseConnectionHandler() {
		return releaseConnectionHandler;
	}

	public ReleaseConnectionHandler getReleaseConnectionAndCloseDataSourceHandler() {
		return releaseConnectionAndCloseDataSourceHandler;
	}

	public ConnectionExceptionHandler getConnectionExceptionHandler() {
		return connectionExceptionHandler;
	}

	public SQLConsumer<Connection> getCommitHandler() {
		return commitHandler;
	}

	public SQLConsumer<Connection> getLastCommitHandler() {
		return lastCommitHandler;
	}

	public SQLConsumer<Connection> getRollbackHandler() {
		return rollbackHandler;
	}

	public static final class Builder {

		private Converters converters = Converters.standard();
		private SqlExecutor sqlExecutor = new StandardOutSqlExecutor();
		private Locale locale = null;
		private SQLFunction<DataSource, Connection> getConnectionHandler = DataSource::getConnection;
		private ReleaseConnectionHandler releaseConnectionHandler = new ReleaseConnectionOnlyHandler();
		private ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler = new ReleaseConnectionAndCloseDataSourceHandler();
		private ConnectionExceptionHandler connectionExceptionHandler = new RollbackExceptionHandler();
		private SQLConsumer<Connection> commitHandler = Connection::commit;
		private SQLConsumer<Connection> lastCommitHandler = Connection::commit;
		private SQLConsumer<Connection> rollbackHandler = Connection::rollback;

		private Builder() {
		}

		private Builder(final SqlappConfig source) {
			this.converters = source.converters;
			this.sqlExecutor = source.sqlExecutor;
			this.locale = source.locale;
			this.getConnectionHandler = source.getConnectionHandler;
			this.releaseConnectionHandler = source.releaseConnectionHandler;
			this.releaseConnectionAndCloseDataSourceHandler = source.releaseConnectionAndCloseDataSourceHandler;
			this.connectionExceptionHandler = source.connectionExceptionHandler;
			this.commitHandler = source.commitHandler;
			this.lastCommitHandler = source.lastCommitHandler;
			this.rollbackHandler = source.rollbackHandler;
		}

		/**
		 * Creates a fresh {@link Converters}, applies {@code customizer}, and freezes
		 * it so caller-owned converter instances are not mutated.
		 */
		public Builder converters(final Consumer<Converters> customizer) {
			Objects.requireNonNull(customizer, "customizer");
			final Converters created = new Converters();
			customizer.accept(created);
			this.converters = created.freeze();
			return this;
		}

		/**
		 * Sets an already frozen {@link Converters} instance.
		 *
		 * @throws IllegalArgumentException if {@code frozenConverters} is not frozen
		 */
		public Builder converters(final Converters frozenConverters) {
			Objects.requireNonNull(frozenConverters, "frozenConverters");
			if (!frozenConverters.isFrozen()) {
				throw new IllegalArgumentException(
						"Converters must be frozen before registering in SqlappConfig; call freeze() or use converters(Consumer<Converters>)");
			}
			this.converters = frozenConverters;
			return this;
		}

		public Builder sqlExecutor(final SqlExecutor sqlExecutor) {
			this.sqlExecutor = Objects.requireNonNull(sqlExecutor, "sqlExecutor");
			return this;
		}

		public Builder locale(final Locale locale) {
			this.locale = locale;
			return this;
		}

		public Builder getConnectionHandler(final SQLFunction<DataSource, Connection> getConnectionHandler) {
			this.getConnectionHandler = Objects.requireNonNull(getConnectionHandler, "getConnectionHandler");
			return this;
		}

		public Builder releaseConnectionHandler(final ReleaseConnectionHandler releaseConnectionHandler) {
			this.releaseConnectionHandler = Objects.requireNonNull(releaseConnectionHandler,
					"releaseConnectionHandler");
			return this;
		}

		public Builder releaseConnectionAndCloseDataSourceHandler(
				final ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler) {
			this.releaseConnectionAndCloseDataSourceHandler = Objects.requireNonNull(
					releaseConnectionAndCloseDataSourceHandler, "releaseConnectionAndCloseDataSourceHandler");
			return this;
		}

		public Builder connectionExceptionHandler(final ConnectionExceptionHandler connectionExceptionHandler) {
			this.connectionExceptionHandler = Objects.requireNonNull(connectionExceptionHandler,
					"connectionExceptionHandler");
			return this;
		}

		public Builder commitHandler(final SQLConsumer<Connection> commitHandler) {
			this.commitHandler = Objects.requireNonNull(commitHandler, "commitHandler");
			return this;
		}

		public Builder lastCommitHandler(final SQLConsumer<Connection> lastCommitHandler) {
			this.lastCommitHandler = Objects.requireNonNull(lastCommitHandler, "lastCommitHandler");
			return this;
		}

		public Builder rollbackHandler(final SQLConsumer<Connection> rollbackHandler) {
			this.rollbackHandler = Objects.requireNonNull(rollbackHandler, "rollbackHandler");
			return this;
		}

		public SqlappConfig build() {
			return new SqlappConfig(this);
		}
	}
}
