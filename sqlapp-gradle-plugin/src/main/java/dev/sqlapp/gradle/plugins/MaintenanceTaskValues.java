package dev.sqlapp.gradle.plugins;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.gradle.api.InvalidUserDataException;

import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;

/**
 * Converts the string values of the maintenance tasks.
 */
final class MaintenanceTaskValues {

	private MaintenanceTaskValues() {
	}

	static Set<MaintenanceKind> kinds(Set<String> names) {
		Set<MaintenanceKind> kinds = EnumSet.noneOf(MaintenanceKind.class);
		for (String name : names) {
			try {
				kinds.add(MaintenanceKind.of(name));
			} catch (IllegalArgumentException e) {
				throw new InvalidUserDataException("only: " + e.getMessage(), e);
			}
		}
		return kinds;
	}

	static Set<MaintenanceOperation> operations(Set<String> names) {
		Set<MaintenanceOperation> operations = EnumSet.noneOf(MaintenanceOperation.class);
		for (String name : names) {
			try {
				operations.add(MaintenanceOperation.valueOf(name.trim()));
			} catch (IllegalArgumentException e) {
				throw new InvalidUserDataException("allowedOperations: unknown operation " + name + "; use one of "
						+ Arrays.toString(MaintenanceOperation.values()), e);
			}
		}
		return operations;
	}

	/**
	 * Splits repeated or comma-separated CLI option values into trimmed non-empty
	 * items while preserving order.
	 */
	static Set<String> splitOptionValues(List<String> values) {
		Set<String> result = new LinkedHashSet<>();
		if (values == null) {
			return result;
		}
		for (String value : values) {
			if (value == null) {
				continue;
			}
			for (String part : value.split(",")) {
				String trimmed = part.trim();
				if (!trimmed.isEmpty()) {
					result.add(trimmed);
				}
			}
		}
		return result;
	}

	/**
	 * @return the count mode of row purge, such as {@code BOUNDED}
	 */
	static dev.sqlapp.data.db.maintenance.purge.CountMode countMode(String name) {
		try {
			return dev.sqlapp.data.db.maintenance.purge.CountMode.valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException | NullPointerException e) {
			throw new InvalidUserDataException("countMode: unknown count mode " + name + "; use one of "
					+ Arrays.toString(dev.sqlapp.data.db.maintenance.purge.CountMode.values()), e);
		}
	}
}
