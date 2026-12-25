package dev.sqlapp.data.db.command.maintenance;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Host-level non-blocking lock file in {@code runDirectory} so concurrent
 * {@link ApplyMaintenanceCommand} runs on the same host do not overlap or
 * delete records while another run is writing them.
 */
public final class MaintenanceRunLock implements AutoCloseable {

	/** File name of the lock inside {@code runDirectory}. */
	public static final String LOCK_FILE_NAME = ".maintenance.lock";

	private final Path lockFile;
	private final FileChannel channel;
	private final FileLock lock;

	private MaintenanceRunLock(final Path lockFile, final FileChannel channel, final FileLock lock) {
		this.lockFile = lockFile;
		this.channel = channel;
		this.lock = lock;
	}

	/**
	 * Acquires the non-blocking exclusive lock in {@code runsDirectory}, creating
	 * the directory if needed.
	 *
	 * @throws CommandException when another process or thread holds the lock or the
	 *                          directory cannot be created or locked
	 */
	public static MaintenanceRunLock tryAcquire(final Path runsDirectory) {
		try {
			Files.createDirectories(runsDirectory);
		} catch (final IOException e) {
			throw new CommandException(
					"The maintenance run cannot be recorded: cannot create run directory " + runsDirectory + ": "
							+ e.getMessage(),
					e);
		}
		final Path lockFile = runsDirectory.resolve(LOCK_FILE_NAME);
		FileChannel channel = null;
		try {
			channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			final FileLock lock = channel.tryLock();
			if (lock == null) {
				channel.close();
				throw new CommandException(
						"Another maintenance apply is already running in " + runsDirectory + " (" + lockFile + ")");
			}
			return new MaintenanceRunLock(lockFile, channel, lock);
		} catch (final OverlappingFileLockException e) {
			closeQuietly(channel);
			throw new CommandException(
					"Another maintenance apply is already running in " + runsDirectory + " (" + lockFile + ")", e);
		} catch (final IOException e) {
			closeQuietly(channel);
			throw new CommandException(
					"The maintenance run cannot be recorded: cannot lock " + lockFile + ": " + e.getMessage(), e);
		}
	}

	public Path getLockFile() {
		return lockFile;
	}

	@Override
	public void close() {
		try {
			if (lock != null && lock.isValid()) {
				lock.release();
			}
		} catch (final IOException ignored) {
			// Closing the channel releases the lock as well.
		} finally {
			closeQuietly(channel);
		}
	}

	private static void closeQuietly(final FileChannel channel) {
		if (channel != null) {
			try {
				channel.close();
			} catch (final IOException ignored) {
				// Best-effort cleanup.
			}
		}
	}
}
