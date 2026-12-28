/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.schemas.properties.object;

import dev.sqlapp.data.schemas.SystemVersioning;

public interface SystemVersioningProperty<T> {

	SystemVersioning getSystemVersioning();

	T setSystemVersioning(SystemVersioning value);
}
