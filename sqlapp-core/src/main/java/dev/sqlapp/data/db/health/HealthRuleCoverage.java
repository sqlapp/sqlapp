/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.List;
import java.util.Objects;

/**
 * What one rule covered in a run.
 *
 * @param ruleId           rule ID
 * @param status           whether the rule was checked
 * @param checkedObjects   number of objects checked, including undecided ones
 * @param excludedObjects  number of visible objects left out by {@code schemas}
 *                         or {@code excludeObjects}
 * @param sources          catalog views read
 * @param incompleteReason why objects can be missing without notice, or
 *                         {@code null}
 */
public record HealthRuleCoverage(String ruleId, Status status, int checkedObjects, int excludedObjects,
		List<String> sources, String incompleteReason) {

	/** Whether a rule was checked. */
	public enum Status {
		/** Every object in scope was visible. */
		CHECKED,
		/** Objects can be missing, for example without a privilege. */
		INCOMPLETE,
		/** This database, or this version of sqlapp for it, does not have the rule. */
		UNSUPPORTED
	}

	public HealthRuleCoverage {
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(status, "status");
		sources = List.copyOf(sources);
	}
}
