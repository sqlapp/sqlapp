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

package dev.sqlapp.data.parameter;

import dev.sqlapp.data.AbstractDto;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.HashCodeBuilder;
import dev.sqlapp.util.ToStringBuilder;

/**
 * Immutable declaration of a template parameter, or {@link #unknown()} when a
 * node's parameters cannot be determined statically.
 */
public final class ParameterDefinition extends AbstractDto {

	public static final String ROW_KEY_PARANETER_NAME = "_row";

	public static final String OFFSET_KEY_PARANETER_NAME = "_offset";

	public static final String COUNTSQL_KEY_PARANETER_NAME = "_countSql";

	public static final String ORDER_BY_KEY_PARANETER_NAME = "_orderBy";

	private static final ParameterDefinition UNKNOWN = new ParameterDefinition(null, null, true);

	private final String name;
	private final String type;
	private final boolean unknown;

	public ParameterDefinition(final String name) {
		this(normalize(name), null, false);
	}

	public ParameterDefinition(final String name, final String type) {
		this(normalize(name), type, false);
	}

	private ParameterDefinition(final String name, final String type, final boolean unknown) {
		this.name = name;
		this.type = type;
		this.unknown = unknown;
	}

	/**
	 * Returns the marker indicating that a node references parameters that cannot
	 * be determined statically.
	 */
	public static ParameterDefinition unknown() {
		return UNKNOWN;
	}

	private static String normalize(final String name) {
		if (name == null) {
			return null;
		}
		final String[] vals = name.split("[+\\-/*]");
		for (String val : vals) {
			val = CommonUtils.trim(val);
			if (CommonUtils.isEmpty(val)) {
				continue;
			}
			if (val.startsWith("'") && val.endsWith("'")) {
				continue;
			}
			if (val.startsWith("\"") && val.endsWith("\"")) {
				continue;
			}
			return val;
		}
		return name;
	}

	/**
	 * @return the parameter name, or {@code null} when {@link #isUnknown()} is {@code true}
	 */
	public String getName() {
		return name;
	}

	/**
	 * @return the declared type, or {@code null}
	 */
	public String getType() {
		return type;
	}

	/**
	 * @return {@code true} when this entry represents parameters that cannot be
	 *         determined statically
	 */
	public boolean isUnknown() {
		return unknown;
	}

	@Override
	protected void buildToString(final ToStringBuilder builder) {
		if (unknown) {
			builder.add("unknown", true);
		} else {
			builder.add("name", getName());
			builder.add("type", getType());
		}
	}

	@Override
	protected void buildHashCode(final HashCodeBuilder builder) {
		builder.append(unknown);
		builder.append(getName());
		builder.append(getType());
	}

	@Override
	public boolean equals(final Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof ParameterDefinition other)) {
			return false;
		}
		return this.unknown == other.unknown
				&& CommonUtils.eq(this.name, other.name)
				&& CommonUtils.eq(this.type, other.type);
	}

	@Override
	public ParameterDefinition clone() {
		return this;
	}
}
