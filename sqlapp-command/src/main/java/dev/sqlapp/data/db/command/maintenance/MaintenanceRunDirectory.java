package dev.sqlapp.data.db.command.maintenance;

import java.io.File;

import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Resolves the directory of the run records of maintenance.
 */
final class MaintenanceRunDirectory {

	/** Default directory of the run records, under the base directory. */
	static final String DEFAULT = "maintenance/runs";

	/**
	 * Default directory of the run records of sqlapp versions with separate
	 * partition maintenance tasks, under the base directory.
	 */
	static final String LEGACY = "partition-maintenance/runs";

	private MaintenanceRunDirectory() {
	}

	/**
	 * @param runDirectory  the directory set, or {@code null}
	 * @param baseDirectory directory the default is under, or {@code null} for the
	 *                      directory of the policy file
	 * @param policyFile    the policy file
	 * @return the directory set, or {@code <base>/maintenance/runs}
	 * @throws CommandException when no directory is set and the legacy default
	 *                          directory exists, because its records may be needed
	 *                          to finish pending detaches and to drop detached
	 *                          tables
	 */
	static File resolve(File runDirectory, File baseDirectory, File policyFile) {
		if (runDirectory != null) {
			return runDirectory;
		}
		File base = baseDirectory != null ? baseDirectory : policyFile.getAbsoluteFile().getParentFile();
		File legacy = new File(base, LEGACY);
		File resolved = new File(base, DEFAULT);
		if (legacy.isDirectory()) {
			throw new CommandException("The run records of an earlier sqlapp version are in " + legacy
					+ ", and the default directory is now " + resolved
					+ ". Set runDirectory to " + legacy
					+ " to keep using them, or move them to the new directory and remove " + legacy
					+ "; starting without them would leave pending detaches and detached tables unhandled");
		}
		return resolved;
	}
}
