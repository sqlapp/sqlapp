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

import com.univocity.parsers.common.CommonParserSettings;

/**
 * Settings shared by the CSV and TSV parsers.
 */
public abstract class TextParserSettings extends TextFileSettings {

	private Integer maxCharsPerColumn;
	private Integer maxColumns;
	private Boolean commentProcessing;
	private Boolean lineSeparatorDetection;

	TextParserSettings() {
	}

	/**
	 * The longest value in characters, 4096 by default; a longer value is an
	 * error.
	 */
	public void setMaxCharsPerColumn(final int maxCharsPerColumn) {
		this.maxCharsPerColumn = maxCharsPerColumn;
	}

	/** The most values in a record, 512 by default; more values are an error. */
	public void setMaxColumns(final int maxColumns) {
		this.maxColumns = maxColumns;
	}

	/** Whether a line that starts with the comment character is skipped. */
	public void setCommentProcessing(final boolean commentProcessing) {
		this.commentProcessing = commentProcessing;
	}

	/**
	 * Whether the line separator is detected from the input. Detection uses one
	 * separator for the whole input; disable it for files with mixed line breaks.
	 */
	public void setLineSeparatorDetection(final boolean lineSeparatorDetection) {
		this.lineSeparatorDetection = lineSeparatorDetection;
	}

	void applyTo(final CommonParserSettings<?> settings) {
		super.applyTo(settings);
		if (maxCharsPerColumn != null) {
			settings.setMaxCharsPerColumn(maxCharsPerColumn);
		}
		if (maxColumns != null) {
			settings.setMaxColumns(maxColumns);
		}
		if (commentProcessing != null) {
			settings.setCommentProcessingEnabled(commentProcessing);
		}
		if (lineSeparatorDetection != null) {
			settings.setLineSeparatorDetectionEnabled(lineSeparatorDetection);
		}
		// Reading on a second thread only changes how failures surface.
		settings.setReadInputOnSeparateThread(false);
	}
}
