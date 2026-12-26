package dev.sqlapp.data.db.maintenance.housekeeping;

import java.util.List;
import java.util.Objects;

/**
 * Result of applying local run-record housekeeping.
 */
public record HousekeepingApplyResult(Status status, List<String> deletedDirectories, List<String> keptDirectories,
		List<String> failedDirectories, List<String> problems) {

	public enum Status {
		APPLIED, NO_CHANGE, NOT_ALLOWED, FAILED
	}

	public HousekeepingApplyResult {
		Objects.requireNonNull(status, "status");
		deletedDirectories = List.copyOf(deletedDirectories);
		keptDirectories = List.copyOf(keptDirectories);
		failedDirectories = List.copyOf(failedDirectories);
		problems = List.copyOf(problems);
	}

	public boolean isSuccessful() {
		return status == Status.APPLIED || status == Status.NO_CHANGE || status == Status.NOT_ALLOWED;
	}
}
