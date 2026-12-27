/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.util.LinkedHashSet;
import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.data.parameter.ParametersContext;

/**
 * Parameters context that records names the template evaluated but the caller
 * did not supply, and lists without values, whose condition the evaluation
 * leaves out. Legacy evaluation accepts both; the facade reports them instead.
 */
final class TrackingParametersContext extends ParametersContext {

	private static final long serialVersionUID = 1L;

	private final Set<String> missing;
	private final Set<String> emptyLists;

	TrackingParametersContext() {
		this(new LinkedHashSet<>(), new LinkedHashSet<>());
	}

	private TrackingParametersContext(final Set<String> missing, final Set<String> emptyLists) {
		this.missing = missing;
		this.emptyLists = emptyLists;
	}

	@Override
	public void onEmptyList(final String name) {
		emptyLists.add(name);
	}

	/**
	 * Why the evaluated SQL must not run although it can be valid: without its list
	 * a condition disappears, and <code>a = 1 AND id NOT IN (...)</code> becomes
	 * <code>a = 1 AND id</code>. Null when every list had a value.
	 */
	String emptyListMessage() {
		if (emptyLists.isEmpty()) {
			return null;
		}
		return "List parameter(s) " + emptyLists + " are empty or null, which would remove their conditions from the SQL;"
				+ " put the condition inside /*if isNotEmpty(" + emptyLists.iterator().next()
				+ ")*/ ... /*end*/, or do not run the statement for an empty list";
	}

	@Override
	public Object get(final String key) {
		if (!containsKeyInternal(key) && !isInternalName(key)) {
			missing.add(key);
		}
		return super.get(key);
	}

	private static boolean isInternalName(final String key) {
		return ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME.equals(key)
				|| ParameterDefinition.ROW_KEY_PARANETER_NAME.equals(key)
				|| ParameterDefinition.OFFSET_KEY_PARANETER_NAME.equals(key);
	}

	Set<String> getMissing() {
		return missing;
	}

	/** A copy for a loop body; what is recorded there is reported here too. */
	@Override
	public TrackingParametersContext clone() {
		final TrackingParametersContext copy = new TrackingParametersContext(missing, emptyLists);
		copy.getInternalMap().putAll(getInternalMap());
		copy.getOperatorMap().putAll(getOperatorMap());
		return copy;
	}
}
