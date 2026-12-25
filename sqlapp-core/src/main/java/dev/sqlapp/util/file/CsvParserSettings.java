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

/**
 * Settings of a {@link CsvParser}. By default a CSV parser reads the format
 * Excel writes: the line separator is detected, {@code ""} is an empty string,
 * an empty field is {@code null}, spaces are kept, no line is a comment and an
 * unescaped quote in a quoted value is an error.
 */
public final class CsvParserSettings extends TextParserSettings {

	private Character delimiter;
	private String emptyValue;
	private boolean emptyValueSet;
	private Boolean keepQuotes;
	private Boolean ignoreLeadingWhitespacesInQuotes;
	private Boolean ignoreTrailingWhitespacesInQuotes;
	private Boolean normalizeLineEndingsWithinQuotes;

	CsvParserSettings() {
	}

	/** The character between values, {@code ','} by default. */
	public void setDelimiter(final char delimiter) {
		this.delimiter = delimiter;
	}

	/** What a quoted empty value ({@code ""}) is read as. */
	public void setEmptyValue(final String emptyValue) {
		this.emptyValue = emptyValue;
		this.emptyValueSet = true;
	}

	/**
	 * Whether a quoted value keeps its quotes, so that a caller can tell a quoted
	 * value from an unquoted one.
	 */
	public void setKeepQuotes(final boolean keepQuotes) {
		this.keepQuotes = keepQuotes;
	}

	/** Whether spaces at the start of a quoted value are removed. */
	public void setIgnoreLeadingWhitespacesInQuotes(final boolean ignoreLeadingWhitespacesInQuotes) {
		this.ignoreLeadingWhitespacesInQuotes = ignoreLeadingWhitespacesInQuotes;
	}

	/** Whether spaces at the end of a quoted value are removed. */
	public void setIgnoreTrailingWhitespacesInQuotes(final boolean ignoreTrailingWhitespacesInQuotes) {
		this.ignoreTrailingWhitespacesInQuotes = ignoreTrailingWhitespacesInQuotes;
	}

	/** Whether line breaks in a quoted value are turned into the line separator. */
	public void setNormalizeLineEndingsWithinQuotes(final boolean normalizeLineEndingsWithinQuotes) {
		this.normalizeLineEndingsWithinQuotes = normalizeLineEndingsWithinQuotes;
	}

	void applyTo(final com.univocity.parsers.csv.CsvParserSettings settings) {
		super.applyTo(settings);
		if (delimiter != null) {
			settings.getFormat().setDelimiter(delimiter);
		}
		if (emptyValueSet) {
			settings.setEmptyValue(emptyValue);
		}
		if (keepQuotes != null) {
			settings.setKeepQuotes(keepQuotes);
		}
		if (ignoreLeadingWhitespacesInQuotes != null) {
			settings.setIgnoreLeadingWhitespacesInQuotes(ignoreLeadingWhitespacesInQuotes);
		}
		if (ignoreTrailingWhitespacesInQuotes != null) {
			settings.setIgnoreTrailingWhitespacesInQuotes(ignoreTrailingWhitespacesInQuotes);
		}
		if (normalizeLineEndingsWithinQuotes != null) {
			settings.setNormalizeLineEndingsWithinQuotes(normalizeLineEndingsWithinQuotes);
		}
	}
}
