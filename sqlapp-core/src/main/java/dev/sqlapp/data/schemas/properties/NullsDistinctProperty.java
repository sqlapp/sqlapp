/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.NullsDistinct;

/** Null treatment of a unique key; null means the default of the database. */
public interface NullsDistinctProperty<T> {

	NullsDistinct getNullsDistinct();

	T setNullsDistinct(NullsDistinct value);
}
