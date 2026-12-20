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

package com.sqlapp.jdbc.client;

import java.util.List;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Logs statements before they run, at DEBUG with the logger of
 * {@link SqlappJdbcClient}.
 *
 * @param values whether bind values are logged too
 */
record SqlLog(boolean values) {

	private static final Logger LOGGER = LogManager.getLogger(SqlappJdbcClient.class);

	/** @param binds called only when bind values are logged */
	void statement(final String identity, final String sql, final Supplier<List<PreparedBind>> binds) {
		if (!LOGGER.isDebugEnabled()) {
			return;
		}
		if (values) {
			LOGGER.debug("SQL [{}]: {} -- parameters: {}", identity, sql,
					binds.get().stream().map(bind -> bind.name() + "=" + bind.value()).toList());
		} else {
			LOGGER.debug("SQL [{}]: {}", identity, sql);
		}
	}
}
