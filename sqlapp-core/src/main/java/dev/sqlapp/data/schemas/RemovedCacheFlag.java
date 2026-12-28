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

package dev.sqlapp.data.schemas;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.util.xml.AbstractSetValue;

/**
 * Reads the removed boolean cache attributes ({@code cache} on a sequence,
 * {@code identityCache} on a column) of older Schema XML. The cache size alone
 * now holds the setting: {@code 0} is no cache. {@code true} only stated the
 * default and is accepted; any other value fails instead of being dropped.
 */
final class RemovedCacheFlag<T> extends AbstractSetValue<T, Object> {

	private final String sizeLabel;

	RemovedCacheFlag(final String sizeLabel) {
		this.sizeLabel = sizeLabel;
	}

	@Override
	public void setValue(final T target, final String name, final Object value) throws XMLStreamException {
		if (value == null || !"true".equalsIgnoreCase(value.toString().trim())) {
			throw new XMLStreamException("The " + name + " attribute was removed: set " + sizeLabel
					+ "=\"0\" for no cache, a positive size, or omit it for the database default");
		}
	}
}
