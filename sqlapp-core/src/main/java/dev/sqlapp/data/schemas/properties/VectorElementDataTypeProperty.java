/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.db.datatype.DataType;

public interface VectorElementDataTypeProperty<T> {

	DataType getVectorElementDataType();

	T setVectorElementDataType(DataType value);
}
