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

package dev.sqlapp.util.file;

import com.univocity.parsers.common.CommonWriterSettings;

/**
 * Settings shared by the CSV and TSV writers. A writer does not limit the length
 * of a value or the number of values in a record.
 */
public abstract class TextWriterSettings extends TextFileSettings {

	private String emptyValue;
	private boolean emptyValueSet;

	TextWriterSettings() {
	}

	/** What an empty string is written as. */
	public void setEmptyValue(final String emptyValue) {
		this.emptyValue = emptyValue;
		this.emptyValueSet = true;
	}

	void applyTo(final CommonWriterSettings<?> settings) {
		super.applyTo(settings);
		if (emptyValueSet) {
			settings.setEmptyValue(emptyValue);
		}
	}
}
