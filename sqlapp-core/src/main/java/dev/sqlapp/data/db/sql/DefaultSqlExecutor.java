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

package dev.sqlapp.data.db.sql;

import java.io.IOException;
import java.util.Collection;

import dev.sqlapp.config.SqlappConfig;

/**
 * Temporary delegation wrapper to {@link SqlappConfig#getSqlExecutor()} until
 * Phase 2 migrates {@code AbstractFile2DataSourceCommand}.
 *
 * @author tatsuo satoh
 */
public class DefaultSqlExecutor extends AbstractSqlExecutor {

	public static SqlExecutor getInstance() {
		return SqlappConfig.getDefault().getSqlExecutor();
	}

	@Override
	public void execute(final SqlOperation... operations) throws Exception {
		SqlappConfig.getDefault().getSqlExecutor().execute(operations);
	}

	@Override
	public void execute(final Collection<SqlOperation> operations) throws Exception {
		SqlappConfig.getDefault().getSqlExecutor().execute(operations);
	}

	@Override
	protected void write(final String value) throws IOException {
		final SqlExecutor executor = SqlappConfig.getDefault().getSqlExecutor();
		if (executor instanceof AbstractSqlExecutor abstractExecutor) {
			abstractExecutor.write(value);
			return;
		}
		throw new UnsupportedOperationException(
				"Configured SqlExecutor does not extend AbstractSqlExecutor: " + executor.getClass().getName());
	}

}
