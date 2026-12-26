/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.List;

/**
 * Objects read from the catalog.
 *
 * @param objects          every visible user object, healthy or not
 * @param sources          catalog views read
 * @param incompleteReason why objects can be missing without notice, for example
 *                         a missing privilege, or {@code null} when every object
 *                         was visible
 */
public record CatalogRead<T>(List<T> objects, List<String> sources, String incompleteReason) {
	public CatalogRead {
		objects = List.copyOf(objects);
		sources = List.copyOf(sources);
	}
}
