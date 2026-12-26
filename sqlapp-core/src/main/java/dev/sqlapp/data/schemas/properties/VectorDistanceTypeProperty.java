/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.VectorDistanceType;

public interface VectorDistanceTypeProperty<T> {

	VectorDistanceType getVectorDistanceType();

	T setVectorDistanceType(VectorDistanceType value);
}
