package dev.sqlapp.data.db.maintenance;

import java.sql.Connection;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Checks the connection that holds an in-JVM run lock for another run.
 * <p>
 * A dialect that keeps a run lock in the JVM releases the lock of a holder
 * whose connection was closed without unlocking it. The Oracle driver, though,
 * makes {@link Connection#isClosed()} wait for the lock of the connection,
 * which a statement running on another thread holds: a run that only tries the
 * run lock then waited as long as the holder's statement, which on Oracle can
 * wait for a row lock without end. The check therefore runs on a virtual thread
 * and waits a bounded time: a connection that does not answer is running a
 * statement, so it is open and the lock is held.
 */
public final class RunLockHolders {

	/** How long a check waits for the holder's connection. */
	public static final Duration CHECK_WAIT = Duration.ofSeconds(1);

	private RunLockHolders() {
	}

	/**
	 * @param holder the connection that holds the lock
	 * @return {@code true} when the connection is closed or fails the check;
	 *         {@code false} when it is open or busy for {@link #CHECK_WAIT}
	 */
	public static boolean isClosed(Connection holder) {
		return isClosed(holder, CHECK_WAIT);
	}

	static boolean isClosed(Connection holder, Duration wait) {
		FutureTask<Boolean> check = new FutureTask<>(holder::isClosed);
		Thread.ofVirtual().name("sqlapp-run-lock-holder-check").start(check);
		try {
			return check.get(wait.toMillis(), TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			return false;
		} catch (ExecutionException e) {
			return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}
}
