/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql.node;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.jdbc.sql.BindParameter;

/**
 * Decides whether a supplied value is one bind value or a list of them.
 */
final class BindValues {

	/** Declared types whose one value can be a Java array or collection. */
	private static final Set<DataType> COMPOSITE_TYPES = Collections.unmodifiableSet(EnumSet.of(DataType.ARRAY,
			DataType.VECTOR, DataType.STRUCT, DataType.JSON, DataType.JSONB, DataType.OTHER, DataType.JAVA_OBJECT,
			DataType.ANY_DATA));

	private BindValues() {
	}

	/** Binary and character arrays are one value; other arrays are lists. */
	static boolean isList(final Object value) {
		return value instanceof Collection || value != null && value.getClass().isArray()
				&& !(value instanceof byte[]) && !(value instanceof Byte[]) && !(value instanceof char[]);
	}

	/** Returns the elements in iteration order, or the value itself if it is no list. */
	static List<Object> toElements(final Object value) {
		if (value instanceof Collection<?> collection) {
			return new ArrayList<>(collection);
		}
		if (!isList(value)) {
			return value == null ? List.of() : List.of(value);
		}
		final int length = Array.getLength(value);
		final List<Object> result = new ArrayList<>(length);
		for (int i = 0; i < length; i++) {
			result.add(Array.get(value, i));
		}
		return result;
	}

	/**
	 * Rejects a list for a bind written with a scalar sample. The type handler of a
	 * resolved Schema column or of a composite type decides for itself.
	 */
	static void requireSingle(final Object value, final BindParameter parameter) {
		if (!isList(value) || parameter.getColumn() != null || COMPOSITE_TYPES.contains(parameter.getDataType())) {
			return;
		}
		final String name = parameter.getName();
		throw new IllegalArgumentException("Parameter " + name + " has a list of values, but /*" + name
				+ "*/ is written for one value. For a list, write IN /*" + name + "*/(0)");
	}
}
