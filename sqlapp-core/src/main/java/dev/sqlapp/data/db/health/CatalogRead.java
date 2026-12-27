/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.List;
import java.util.Set;

/**
 * Objects read from the catalog.
 *
 * @param objects          every visible user object, healthy or not
 * @param sources          catalog views read
 * @param incompleteReason why objects can be missing without notice, for example
 *                         a missing privilege, or {@code null} when every object
 *                         was visible
 * @param completeSchemas  schemas of which every object is visible although
 *                         {@code incompleteReason} is set; a check of only
 *                         these is complete
 */
public record CatalogRead<T>(List<T> objects, List<String> sources, String incompleteReason,
		Set<String> completeSchemas) {
	public CatalogRead {
		objects = List.copyOf(objects);
		sources = List.copyOf(sources);
		completeSchemas = Set.copyOf(completeSchemas);
	}

	/** A read for which no schema is known to be complete when a reason is given. */
	public CatalogRead(final List<T> objects, final List<String> sources, final String incompleteReason) {
		this(objects, sources, incompleteReason, Set.of());
	}
}
