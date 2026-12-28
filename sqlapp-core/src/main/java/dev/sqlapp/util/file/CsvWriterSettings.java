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
 * Settings of a {@link CsvWriter}. By default a value is quoted only when it
 * needs quotes.
 */
public final class CsvWriterSettings extends TextWriterSettings {

	private Character delimiter;
	private Boolean quoteAllFields;
	private Boolean quoteNulls;
	private Boolean normalizeLineEndingsWithinQuotes;

	CsvWriterSettings() {
	}

	/** The character between values, {@code ','} by default. */
	public void setDelimiter(final char delimiter) {
		this.delimiter = delimiter;
	}

	/** Whether every value is quoted. */
	public void setQuoteAllFields(final boolean quoteAllFields) {
		this.quoteAllFields = quoteAllFields;
	}

	/**
	 * Whether the null value is quoted when {@link #setQuoteAllFields(boolean)}
	 * quotes values.
	 */
	public void setQuoteNulls(final boolean quoteNulls) {
		this.quoteNulls = quoteNulls;
	}

	/** Whether line breaks in a value are written as the line separator. */
	public void setNormalizeLineEndingsWithinQuotes(final boolean normalizeLineEndingsWithinQuotes) {
		this.normalizeLineEndingsWithinQuotes = normalizeLineEndingsWithinQuotes;
	}

	void applyTo(final com.univocity.parsers.csv.CsvWriterSettings settings) {
		super.applyTo(settings);
		if (delimiter != null) {
			settings.getFormat().setDelimiter(delimiter);
		}
		if (quoteAllFields != null) {
			settings.setQuoteAllFields(quoteAllFields);
		}
		if (quoteNulls != null) {
			settings.setQuoteNulls(quoteNulls);
		}
		if (normalizeLineEndingsWithinQuotes != null) {
			settings.setNormalizeLineEndingsWithinQuotes(normalizeLineEndingsWithinQuotes);
		}
	}
}
