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

import com.univocity.parsers.common.CommonSettings;

/**
 * Settings shared by the CSV and TSV parsers and writers. A setting that is not
 * set keeps the default of the parser or writer.
 */
public abstract class TextFileSettings {

	private Boolean ignoreLeadingWhitespaces;
	private Boolean ignoreTrailingWhitespaces;
	private Boolean skipEmptyLines;
	private Integer errorContentLength;
	private String lineSeparator;
	private String nullValue;
	private boolean nullValueSet;

	TextFileSettings() {
	}

	/** Whether spaces before a value are removed. */
	public void setIgnoreLeadingWhitespaces(final boolean ignoreLeadingWhitespaces) {
		this.ignoreLeadingWhitespaces = ignoreLeadingWhitespaces;
	}

	/** Whether spaces after a value are removed. */
	public void setIgnoreTrailingWhitespaces(final boolean ignoreTrailingWhitespaces) {
		this.ignoreTrailingWhitespaces = ignoreTrailingWhitespaces;
	}

	/** Whether empty lines are skipped. */
	public void setSkipEmptyLines(final boolean skipEmptyLines) {
		this.skipEmptyLines = skipEmptyLines;
	}

	/**
	 * How many characters of the input an error message shows. {@code 0} leaves the
	 * values out, for example when they can be personal data.
	 */
	public void setErrorContentLength(final int errorContentLength) {
		this.errorContentLength = errorContentLength;
	}

	/** The line separator, for example {@code "\n"}. */
	public void setLineSeparator(final String lineSeparator) {
		this.lineSeparator = lineSeparator;
	}

	/**
	 * The text that stands for {@code null}: what an empty field is read as, or
	 * what a {@code null} value is written as.
	 */
	public void setNullValue(final String nullValue) {
		this.nullValue = nullValue;
		this.nullValueSet = true;
	}

	void applyTo(final CommonSettings<?> settings) {
		if (ignoreLeadingWhitespaces != null) {
			settings.setIgnoreLeadingWhitespaces(ignoreLeadingWhitespaces);
		}
		if (ignoreTrailingWhitespaces != null) {
			settings.setIgnoreTrailingWhitespaces(ignoreTrailingWhitespaces);
		}
		if (skipEmptyLines != null) {
			settings.setSkipEmptyLines(skipEmptyLines);
		}
		if (errorContentLength != null) {
			settings.setErrorContentLength(errorContentLength);
		}
		if (lineSeparator != null) {
			settings.getFormat().setLineSeparator(lineSeparator);
		}
		if (nullValueSet) {
			settings.setNullValue(nullValue);
		}
	}
}
