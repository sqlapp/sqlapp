package dev.sqlapp.data.db.command.maintenance;

import java.util.EnumSet;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;

/**
 * Chooses the kinds of maintenance a command runs.
 */
final class MaintenanceKinds {

	private MaintenanceKinds() {
	}

	/**
	 * @param policies policies of the file
	 * @param only     kinds asked for, or empty for every section of the file
	 * @return the kinds to run, in the order of {@link MaintenanceKind}
	 * @throws CommandException when a kind asked for has no section in the file
	 */
	static Set<MaintenanceKind> select(MaintenancePolicyFile.Policies policies, Set<MaintenanceKind> only) {
		if (only == null || only.isEmpty()) {
			return EnumSet.copyOf(policies.kinds());
		}
		for (MaintenanceKind kind : only) {
			if (!policies.kinds().contains(kind)) {
				throw new CommandException("only names " + kind.sectionName()
						+ ", but the policy file has no " + kind.sectionName() + " section");
			}
		}
		return EnumSet.copyOf(only);
	}
}
