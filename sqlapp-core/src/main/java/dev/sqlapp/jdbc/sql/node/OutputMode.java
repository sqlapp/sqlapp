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

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * How {@code /*#expr;mode*&#47;} and {@code /*$expr;mode*&#47;sample} write a
 * value as SQL text.
 */
public enum OutputMode {
	/** One identifier, quoted as a whole by the dialect. */
	IDENTIFIER("identifier"),
	/** One SQL literal, chosen by the type of the value. */
	LITERAL("literal"),
	/** A checked ordering list. */
	ORDER_BY("orderBy"),
	/** Unchanged text, for trusted structure only. */
	RAW("raw");

	private final String text;

	OutputMode(final String text) {
		this.text = text;
	}

	/** @return the spelling in a template */
	public String getText() {
		return text;
	}

	/** @return the mode with the given spelling, ignoring case, or {@code null} */
	static OutputMode parse(final String text) {
		for (final OutputMode mode : values()) {
			if (mode.text.equalsIgnoreCase(text)) {
				return mode;
			}
		}
		return null;
	}

	static String spellings() {
		return Arrays.stream(values()).map(OutputMode::getText).collect(Collectors.joining(", "));
	}
}
