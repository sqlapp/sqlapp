/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-gradle-plugin.
 *
 * sqlapp-gradle-plugin is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-gradle-plugin is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-gradle-plugin.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.gradle.plugins.extension;

import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;

import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;

public abstract class ConvertersExtension {

	private Converters converters;

	private Boolean enumEmptyToNull;

	@Input
	@Optional
	public Boolean getEnumEmptyToNull() {
		return this.enumEmptyToNull;
	}

	@Internal
	public Converters getConverters() {
		if (this.converters == null) {
			this.converters = new Converters();
			if (this.enumEmptyToNull != null) {
				this.converters.setEnumEmptyToNull(this.enumEmptyToNull);
			}
		}
		return this.converters;
	}

	public boolean hasCustomConverters() {
		return this.converters != null;
	}

	/**
	 * 
	 * @param clazz
	 * @param converter
	 */
	public void put(final Class<?> clazz, final Converter<?> converter) {
		getConverters().put(clazz, converter);
	}

	/**
	 * 
	 * @param name
	 * @param converter
	 */
	public void put(final String name, final Converter<?> converter) {
		getConverters().put(name, converter);
	}

	/**
	 * @param enumEmptyToNull the enumEmptyToNull to set
	 */
	public void setEnumEmptyToNull(final boolean enumEmptyToNull) {
		this.enumEmptyToNull = enumEmptyToNull;
		if (this.converters != null) {
			this.converters.setEnumEmptyToNull(enumEmptyToNull);
		}
	}
}
