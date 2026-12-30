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

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.Locale;

import dev.sqlapp.util.CommonUtils;

/**
 * LocaleType Converter
 * 
 * @author SATOH
 *
 */
public class LocaleConverter extends AbstractConverter<Locale> {


	private boolean toLanguageTag = true;

	@Override
	public Locale convertObject(Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (isEmpty(value)) {
			return getDefaultValue();
		} else if (value instanceof Locale) {
			return (Locale) value;
		}
		final String trimmed = value.toString().trim();
		if (trimmed.isEmpty()) {
			return getDefaultValue();
		}
		final Locale locale = CommonUtils.getLocale(trimmed);
		if (locale != null) {
			return locale;
		}
		try {
			return new Locale.Builder().setLanguageTag(trimmed.replace('_', '-')).build();
		} catch (final java.util.IllformedLocaleException e) {
			throw new ConverterException("Invalid locale: " + value, e);
		}
	}

	@Override
	public String format(Locale value) {
		if (value == null) {
			return null;
		}
		if (isToLanguageTag()) {
			final String lang = value.toLanguageTag();
			if ("no".equals(lang)) {
				return "nb";
			} else if ("no-NO".equals(lang)) {
				return "nb-NO";
			}
			return lang;
		}
		return value.toString();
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
		if (!(obj instanceof LocaleConverter)) {
			return false;
		}
		final LocaleConverter other = (LocaleConverter) obj;
		return this.toLanguageTag == other.toLanguageTag;
	}

	public boolean isToLanguageTag() {
		return toLanguageTag;
	}

	public LocaleConverter setToLanguageTag(boolean toLanguageTag) {
		checkMutable();
		this.toLanguageTag = toLanguageTag;
		return this;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	public Locale copy(Object obj) {
		if (obj == null) {
			return null;
		}
		return (Locale) convertObject(obj);
	}
}
