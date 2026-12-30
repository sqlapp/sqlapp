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

package dev.sqlapp.data.converter;

import static dev.sqlapp.util.CommonUtils.trim;

/**
 * TRIM付き文字列のコンバーター
 * 
 * @author SATOH
 *
 */
public class TrimStringConverter extends StringConverter {


	public TrimStringConverter() {
		super();
	}

	@Override
	public String convertObject(Object value) {
		if (value == null) {
			return getDefaultValue();
		}
		final String converted = super.convertObject(value);
		return converted == null ? null : super.format(trim(converted));
	}

	@Override
	public String format(String value) {
		return super.format(trim(value));
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof TrimStringConverter)) {
			return false;
		}
		return true;
	}
}