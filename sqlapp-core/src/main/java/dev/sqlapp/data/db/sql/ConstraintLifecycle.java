/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.ConstraintStateSupport;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.Table;

/** Shared resolution of explicit true requests that cannot require lifecycle SQL. */
public final class ConstraintLifecycle {
	private ConstraintLifecycle() { }

	private static boolean suppressTrue(Boolean original, Boolean requested, ConstraintStateSupport support) {
		return original == null && Boolean.TRUE.equals(requested) && support != ConstraintStateSupport.MUTABLE;
	}

	/** Preserves the caller's model and leaves omitted axes for dialect coupling. */
	public static Constraint normalize(Dialect dialect, Constraint original, Constraint requested) {
		Constraint capabilities = resolvedForCapabilities(original, requested);
		if (!suppressTrue(original.getEnforced(), requested.getEnforced(), dialect.getConstraintEnforcementSupport(capabilities))
				&& !suppressTrue(original.getValidated(), requested.getValidated(), dialect.getConstraintValidationSupport(capabilities)))
			return requested;
		Table table = requested.getAncestor(Table.class);
		Constraint result = table == null ? requested.clone()
				: table.clone().getConstraints().get(table.getConstraints().indexOf(requested));
		if (suppressTrue(original.getEnforced(), requested.getEnforced(), dialect.getConstraintEnforcementSupport(capabilities)))
			result.setEnforced(null);
		if (suppressTrue(original.getValidated(), requested.getValidated(), dialect.getConstraintValidationSupport(capabilities)))
			result.setValidated(null);
		return result;
	}

	/** Unfulfilled requests are reported on every diff until they can be confirmed. */
	public static List<String> unconfirmedRequests(Dialect dialect, Constraint original, Constraint requested) {
		List<String> messages = new ArrayList<>();
		if (original == null) return messages;
		Constraint capabilities = resolvedForCapabilities(original, requested);
		if (original.getEnforced() == null && Boolean.TRUE.equals(requested.getEnforced())
				&& dialect.getConstraintEnforcementSupport(capabilities) == ConstraintStateSupport.UNKNOWN)
			messages.add(message(requested, "enforced"));
		if (original.getValidated() == null && Boolean.TRUE.equals(requested.getValidated())
				&& dialect.getConstraintValidationSupport(capabilities) == ConstraintStateSupport.UNKNOWN)
			messages.add(message(requested, "validated"));
		return messages;
	}

	private static Constraint resolvedForCapabilities(Constraint original, Constraint requested) {
		if (requested.getEnforced() != null || original.getEnforced() == null) return requested;
		Constraint resolved = requested.clone();
		resolved.setEnforced(original.getEnforced());
		return resolved;
	}

	private static String message(Constraint constraint, String axis) {
		return "Requested " + axis + "=true cannot be guaranteed for constraint " + constraint.getName()
				+ "; the target dialect cannot establish or confirm this state. No lifecycle SQL is applied for this axis.";
	}
}
