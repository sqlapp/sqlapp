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

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collection;

import javax.sql.DataSource;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.sqlapp.util.DbUtils;

/**
 * データソースのOperationExecutor
 * 
 * @author tatsuo satoh
 * 
 */
public class DataSourceSqlExecutor implements SqlExecutor {

	private static final Logger logger = LogManager.getLogger(DataSourceSqlExecutor.class);

	private DataSource dataSource = null;

	public DataSourceSqlExecutor() {

	}

	public DataSourceSqlExecutor(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.operation.OperationExecuter#execute(java.util
	 * .Collection)
	 */
	@Override
	public void execute(Collection<SqlOperation> operations) throws SQLException {
		Connection connection = null;
		Statement statement = null;
		try {
			connection = getConnection();
			statement = connection.createStatement();
			for (SqlOperation operation : operations) {
				if (operation == null || isEmpty(operation.getSqlText())) {
					continue;
				}
				if (operation.getSqlType() == SqlType.COMMENT && !operation.isDirectExecution()) {
					logger.warn(operation.getSqlText());
					continue;
				}
				operation.execute(statement);
			}
		} finally {
			DbUtils.close(statement);
			DbUtils.close(connection);
		}
	}

	@Override
	public void execute(SqlOperation... operations) throws SQLException {
		execute(Arrays.asList(operations));
	}

	protected Connection getConnection() throws SQLException {
		Connection connection = getDataSource().getConnection();
		return connection;
	}

	/**
	 * @return the dataSource
	 */
	public DataSource getDataSource() {
		return dataSource;
	}

	/**
	 * @param dataSource the dataSource to set
	 */
	public void setDataSource(DataSource dataSource) {
		this.dataSource = dataSource;
	}

}
