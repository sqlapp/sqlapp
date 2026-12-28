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

package dev.sqlapp.data.schemas;

import java.util.regex.Pattern;

import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.ToStringBuilder;

/**
 * オブジェクト名ホルダー
 * 
 * @author tatsuo satoh
 * 
 */
public class ObjectNameHolder {

	public ObjectNameHolder() {
	}

	public ObjectNameHolder(String name) {
		String[] splits = name.split("\\.");
		setObjectName(CommonUtils.last(splits));
	}

	/**
	 * Compiles a name with {@code *} wildcards. Every other character matches
	 * itself, so {@code BIN$*} matches names that start with {@code BIN$}.
	 *
	 * @param name a name that may contain {@code *}
	 * @return the pattern, or {@code null} when the name has no wildcard
	 */
	static Pattern wildcardPattern(final String name) {
		if (name == null || name.indexOf('*') < 0) {
			return null;
		}
		final StringBuilder regex = new StringBuilder();
		int start = 0;
		for (int i = name.indexOf('*'); i >= 0; i = name.indexOf('*', start)) {
			if (i > start) {
				regex.append(Pattern.quote(name.substring(start, i)));
			}
			regex.append(".*");
			start = i + 1;
		}
		if (start < name.length()) {
			regex.append(Pattern.quote(name.substring(start)));
		}
		return Pattern.compile(regex.toString());
	}

	public boolean match(String catalogName, String schemaName, String name) {
		return matchObjectName(name);
	}

	private boolean matchObjectName(String name) {
		if (objectNamePattern != null) {
			return name != null && objectNamePattern.matcher(name).matches();
		}
		return CommonUtils.eq(getObjectName(), name);
	}

	private String objectName = null;

	private Pattern objectNamePattern = null;

	/**
	 * @return the objectName
	 */
	public String getObjectName() {
		return objectName;
	}

	/**
	 * @param objectName the objectName to set
	 */
	public void setObjectName(String objectName) {
		objectNamePattern = wildcardPattern(objectName);
		this.objectName = objectName;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#toString()
	 */
	@Override
	public String toString() {
		ToStringBuilder builder = new ToStringBuilder(this.getClass());
		builder.add("objectName", objectName);
		return builder.toString();
	}
}
