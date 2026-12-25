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

package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.converter.Converters;

/**
 * Number of values a sequence caches. {@code null} is the database default,
 * {@code 0} is no cache ({@code NOCACHE}, {@code NO CACHE}, or {@code CACHE 1}
 * on databases where one cached value means no cache) and {@code n} is
 * {@code CACHE n}.
 * 
 * @author satoh
 * 
 */
public interface CacheSizeProperty<T> {

	Integer getCacheSize();

	T setCacheSize(Integer value);

	@SuppressWarnings("unchecked")
	default T setCacheSize(Number value) {
		setCacheSize(Converters.getDefault().convertObject(value, Integer.class));
		return (T) this;
	}

	@SuppressWarnings("unchecked")
	default T setCacheSize(int value) {
		setCacheSize(Converters.getDefault().convertObject(value, Integer.class));
		return (T) this;
	}

}
