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
 * Settings of a {@link TsvParser}. TSV has no quotes: a tab, a line break or a
 * backslash in a value is written as {@code \t}, {@code \n}, {@code \r} or
 * {@code \\}, and the parser decodes them. By default spaces around a value are
 * removed and a line starting with {@code #} is a comment.
 */
public final class TsvParserSettings extends TextParserSettings {

	TsvParserSettings() {
	}
}
