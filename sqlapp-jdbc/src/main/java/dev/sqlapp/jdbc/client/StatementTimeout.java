/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;

/**
 * Applies one timeout policy to JDBC used by the facade and shared executors.
 */
final class StatementTimeout {
	private StatementTimeout() {
	}

	static ConnectionProvider provider(final ConnectionProvider delegate, final Integer seconds) {
		return new ConnectionProvider() {
			@Override
			public ConnectionLease acquire() throws SQLException {
				return lease(delegate.acquire(), seconds);
			}

			@Override
			public ConnectionLease acquireForWrite() throws SQLException {
				return lease(delegate.acquireForWrite(), seconds);
			}
		};
	}

	private static ConnectionProvider.ConnectionLease lease(final ConnectionProvider.ConnectionLease delegate,
			final Integer seconds) throws SQLException {
		if (seconds == null || seconds == 0) {
			// Whether an external deadline exists is fixed for the lease; without a limit
			// the connection is returned unwrapped, so the default path has no proxy.
			final Integer remaining;
			try {
				remaining = delegate.remainingTimeoutSeconds();
			} catch (SQLException | RuntimeException | Error failure) {
				try {
					delegate.release();
				} catch (final SQLException cleanup) {
					failure.addSuppressed(cleanup);
				}
				throw failure;
			}
			if (remaining == null) {
				return delegate;
			}
		}
		final Policy policy = new Policy(delegate, seconds);
		final Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, new ConnectionHandler(delegate.connection(), policy));
		return new ConnectionProvider.ConnectionLease() {
			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public boolean ownsTransaction() {
				return delegate.ownsTransaction();
			}

			@Override
			public Integer remainingTimeoutSeconds() throws SQLException {
				return policy.seconds(null);
			}

			@Override
			public void release() throws SQLException {
				delegate.release();
			}

			@Override
			public void discard() throws SQLException {
				delegate.discard();
			}
		};
	}

	private record ConnectionHandler(Connection delegate, Policy policy)
			implements java.lang.reflect.InvocationHandler {
		@Override
		public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
			final Object identity = identity(proxy, method, args);
			if (identity != null) {
				return identity;
			}
			if (method.getName().equals("unwrap") && ((Class<?>) args[0]).isInstance(proxy)) {
				return proxy;
			}
			if (method.getName().equals("isWrapperFor") && ((Class<?>) args[0]).isInstance(proxy)) {
				return true;
			}
			final boolean creates = method.getName().equals("createStatement")
					|| method.getName().equals("prepareStatement") || method.getName().equals("prepareCall");
			if (creates) {
				policy.seconds(null);
			}
			final Object result = StatementTimeout.invoke(delegate, method, args);
			return creates ? statement((Statement) result, (Connection) proxy, policy) : result;
		}
	}

	/** The connection received by shared bulk executors carries the same policy. */
	static boolean isLimited(final Connection connection) throws SQLException {
		if (Proxy.isProxyClass(connection.getClass())
				&& Proxy.getInvocationHandler(connection) instanceof ConnectionHandler handler) {
			final Integer seconds = handler.policy().seconds(null);
			return seconds != null && seconds > 0;
		}
		return false;
	}

	private static Statement statement(final Statement delegate, final Connection connection, final Policy policy)
			throws SQLException {
		final Class<?> type = delegate instanceof CallableStatement ? CallableStatement.class
				: delegate instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
		final class Handler implements java.lang.reflect.InvocationHandler {
			private Integer requested;
			private Integer applied;

			private void apply() throws SQLException {
				final Integer seconds = policy.seconds(requested);
				if (seconds != null || requested != null) {
					final int effective = seconds == null ? 0 : seconds;
					if (!java.util.Objects.equals(applied, effective)) {
						delegate.setQueryTimeout(effective);
						applied = effective;
					}
				}
			}

			@Override
			public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
				final Object identity = identity(proxy, method, args);
				if (identity != null) {
					return identity;
				}
				if (method.getName().equals("getConnection")) {
					return connection;
				}
				if (method.getName().equals("unwrap") && ((Class<?>) args[0]).isInstance(proxy)) {
					return proxy;
				}
				if (method.getName().equals("isWrapperFor") && ((Class<?>) args[0]).isInstance(proxy)) {
					return true;
				}
				if (method.getName().equals("setQueryTimeout")) {
					if ((Integer) args[0] < 0) {
						throw new SQLException("queryTimeout must not be negative");
					}
					requested = (Integer) args[0];
					apply();
					return null;
				}
				if (method.getName().startsWith("execute")) {
					apply();
				}
				return StatementTimeout.invoke(delegate, method, args);
			}
		}
		final Handler handler = new Handler();
		try {
			handler.apply();
			return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[] { type },
					handler);
		} catch (SQLException | RuntimeException | Error failure) {
			try {
				delegate.close();
			} catch (final SQLException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	private record Policy(ConnectionProvider.ConnectionLease lease, Integer configured) {
		Integer seconds(final Integer requested) throws SQLException {
			final Integer remaining = lease.remainingTimeoutSeconds();
			if (remaining != null && remaining <= 0) {
				throw new SQLTimeoutException("The transaction timeout has expired");
			}
			return minimum(minimum(configured, requested), remaining);
		}
	}

	private static Integer minimum(final Integer first, final Integer second) {
		if (first == null || first == 0) {
			return second;
		}
		if (second == null || second == 0) {
			return first;
		}
		return Math.min(first, second);
	}

	/**
	 * Proxy identity for equals and hashCode, so that a wrapped connection or
	 * statement equals itself; null for every other method.
	 */
	private static Object identity(final Object proxy, final Method method, final Object[] args) {
		if (method.getName().equals("equals") && method.getParameterCount() == 1) {
			return proxy == args[0];
		}
		if (method.getName().equals("hashCode") && method.getParameterCount() == 0) {
			return System.identityHashCode(proxy);
		}
		return null;
	}

	private static Object invoke(final Object target, final Method method, final Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (final InvocationTargetException failure) {
			throw failure.getCause();
		}
	}
}
