/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

/**
 * A data source that loses one real connection at a chosen statement, so that
 * the caller cannot know whether the database applied it. Connections opened
 * afterwards work.
 */
public final class LostConnection {

	private LostConnection() {
	}

	/** Ends the session of a connection and returns the error that its user sees. */
	@FunctionalInterface
	public interface Loss {
		SQLException lose(Connection connection) throws SQLException;
	}

	/**
	 * @param text    part of the SQL whose transaction is affected
	 * @param applied {@code true} to commit before the connection is lost
	 */
	public static DataSource atCommitAfter(DataSource dataSource, String text, boolean applied) {
		return wrap(dataSource, text, applied, true, LostConnection::abort);
	}

	/**
	 * @param text    part of the SQL, on a database whose DDL commits on its own
	 * @param applied {@code true} to run the statement before the connection is
	 *                lost
	 * @param loss    ends the session
	 */
	public static DataSource atStatement(DataSource dataSource, String text, boolean applied, Loss loss) {
		return wrap(dataSource, text, applied, false, loss);
	}

	private static DataSource wrap(DataSource dataSource, String text, boolean applied, boolean atCommit,
			Loss loss) {
		AtomicBoolean lost = new AtomicBoolean();
		return proxy(DataSource.class, (proxy, method, args) -> {
			Object result = invoke(dataSource, method, args);
			return result instanceof Connection connection
					? connection(connection, text, applied, atCommit, loss, lost)
					: result;
		});
	}

	private static Connection connection(Connection connection, String text, boolean applied, boolean atCommit,
			Loss loss, AtomicBoolean lost) {
		AtomicBoolean executed = new AtomicBoolean();
		return proxy(Connection.class, (proxy, method, args) -> {
			if (method.getName().equals("commit") && executed.get() && lost.compareAndSet(false, true)) {
				if (applied) {
					connection.commit();
				}
				throw loss.lose(connection);
			}
			Object result = invoke(connection, method, args);
			if (!method.getName().equals("createStatement")) {
				return result;
			}
			Statement statement = (Statement) result;
			return proxy(Statement.class, (p, m, a) -> {
				boolean matches = m.getName().equals("execute") && ((String) a[0]).contains(text);
				if (matches && !atCommit && lost.compareAndSet(false, true)) {
					if (applied) {
						invoke(statement, m, a);
					}
					throw loss.lose(connection);
				}
				Object value = invoke(statement, m, a);
				if (matches) {
					executed.set(true);
				}
				return value;
			});
		});
	}

	private static SQLException abort(Connection connection) throws SQLException {
		connection.abort(Runnable::run);
		return new SQLNonTransientConnectionException("The connection was lost by the test", "08006");
	}

	private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (InvocationTargetException e) {
			throw e.getCause();
		}
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type
				.cast(Proxy.newProxyInstance(LostConnection.class.getClassLoader(), new Class<?>[] { type }, handler));
	}
}
