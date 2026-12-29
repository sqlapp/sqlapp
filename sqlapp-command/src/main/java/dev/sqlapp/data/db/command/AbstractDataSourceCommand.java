/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;

import javax.sql.DataSource;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.TimestampConverter;
import dev.sqlapp.data.db.command.properties.CommitLogEnabledProperty;
import dev.sqlapp.data.db.command.properties.DataSourceProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.jdbc.ReleaseConnectionHandler;
import dev.sqlapp.jdbc.function.ExceptionConsumer;
import dev.sqlapp.jdbc.function.SQLConsumer;
import dev.sqlapp.util.OutputTextBuilder;

public abstract class AbstractDataSourceCommand extends AbstractCommand
		implements DataSourceProperty, CommitLogEnabledProperty {

	private DataSource dataSource;

	private boolean closeDataSource = false;

	private final Converters outputTextBuilderConverters = newConverters();

	private ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler = null;

	private ReleaseConnectionHandler releaseConnectionHandler = null;

	private SQLConsumer<Connection> commitHandler = null;

	private SQLConsumer<Connection> lastCommitHandler = null;

	private SQLConsumer<Connection> rollbackHandler = null;

	private boolean commitLogEnabled = false;

	protected Converters newConverters() {
		final Converters converters = new Converters();
		final TimestampConverter converter = converters.getConverter(Timestamp.class);
		converter.getZonedDateTimeConverter().setFormat("uuuu-MM-dd HH:mm:ss");
		return converters;
	}

	protected OutputTextBuilder createOutputTextBuilder() {
		final OutputTextBuilder builder = new OutputTextBuilder();
		builder.setConverters(outputTextBuilderConverters);
		return builder;
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource DataSource
	 * @param cons       行う処理
	 */
	protected void execute(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		if (this.isCloseDataSource()) {
			executeTranInternal(dataSource, cons, getReleaseConnectionAndCloseDataSourceHandler());
		} else {
			executeTranInternal(dataSource, cons, getReleaseConnectionHandler());
		}
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource               DataSource
	 * @param cons                     行う処理
	 * @param releaseConnectionHandler ReleaseConnectionHandler
	 */
	private void executeTranInternal(DataSource dataSource, ExceptionConsumer<Connection> cons,
			ReleaseConnectionHandler releaseConnectionHandler) {
		final Connection connection = getConnection(dataSource, releaseConnectionHandler);
		try {
			connection.setAutoCommit(false);
			cons.accept(connection);
			commit(connection, getLastCommitHandler());
		} catch (Exception e) {
			logger.error(e.getMessage(), e);
			try {
				rollback(connection);
			} catch (RuntimeException rollbackFailure) {
				if (e != rollbackFailure) {
					e.addSuppressed(rollbackFailure);
				}
			}
			getExceptionHandler().handle(e);
		} finally {
			execute(() -> {
				if (releaseConnectionHandler != null) {
					releaseConnectionHandler.accept(dataSource, connection);
				}
			});
		}
	}

	/**
	 * Executes without a transaction and never closes the {@link DataSource},
	 * regardless of {@link #isCloseDataSource()}. Intended for nested or borrowed
	 * executions (such as {@code MigrationCommand} inside an outer execution). For
	 * standalone non-transactional executions that should follow
	 * {@code closeDataSource}, use {@link #executeNoTranAndClose}.
	 */
	protected void executeNoTran(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		executeInternal(dataSource, cons, getReleaseConnectionHandler());
	}

	/**
	 * Reads within a transaction when supported by the source. Nontransactional
	 * sources provide their native per-query consistency, without a snapshot
	 * promise.
	 */
	protected void executeSourceRead(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		executeNoTranAndClose(dataSource, connection -> {
			if (!connection.getMetaData().supportsTransactions()) {
				cons.accept(connection);
				return;
			}
			connection.setAutoCommit(false);
			try {
				cons.accept(connection);
				commit(connection, getLastCommitHandler());
			} catch (Exception failure) {
				try {
					rollback(connection);
				} catch (RuntimeException rollbackFailure) {
					if (failure != rollbackFailure)
						failure.addSuppressed(rollbackFailure);
				}
				throw failure;
			}
		});
	}

	/**
	 * Executes without an outer transaction while retaining the command's normal
	 * connection and data-source release policy.
	 */
	protected void executeNoTranAndClose(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		if (this.isCloseDataSource()) {
			executeInternal(dataSource, cons, getReleaseConnectionAndCloseDataSourceHandler());
		} else {
			executeInternal(dataSource, cons, getReleaseConnectionHandler());
		}
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource               DataSource
	 * @param cons                     行う処理
	 * @param releaseConnectionHandler ReleaseConnectionHandler
	 */
	private void executeInternal(DataSource dataSource, ExceptionConsumer<Connection> cons,
			ReleaseConnectionHandler releaseConnectionHandler) {
		final Connection connection = getConnection(dataSource, releaseConnectionHandler);
		try {
			cons.accept(connection);
		} catch (Exception e) {
			logger.error(e.getMessage(), e);
			getExceptionHandler().handle(e);
		} finally {
			execute(() -> {
				if (releaseConnectionHandler != null) {
					releaseConnectionHandler.accept(dataSource, connection);
				}
			});
		}
	}

	/**
	 * Gets a connection. When that fails, the given handler is called with a
	 * {@code null} connection, and its own failure is added to the original one.
	 */
	private Connection getConnection(DataSource dataSource, ReleaseConnectionHandler releaseConnectionHandler) {
		try {
			return dataSource.getConnection();
		} catch (SQLException e) {
			logger.error(e.getMessage(), e);
			try {
				if (releaseConnectionHandler != null)
					releaseConnectionHandler.accept(dataSource, null);
			} catch (SQLException | RuntimeException cleanupFailure) {
				if (e != cleanupFailure)
					e.addSuppressed(cleanupFailure);
			}
			throw new RuntimeException(e);
		}
	}

	protected void commit(Connection connection) {
		commit(connection, getCommitHandler());
	}

	private void commit(Connection connection, SQLConsumer<Connection> commitHandler) {
		execute(() -> {
			if (commitHandler != null) {
				commitHandler.accept(connection);
				if (isCommitLogEnabled()) {
					this.info("commit");
				} else {
					this.debug("commit");
				}
			}
		});
	}

	protected void rollback(Connection connection) {
		execute(() -> {
			final SQLConsumer<Connection> handler = getRollbackHandler();
			if (handler != null) {
				handler.accept(connection);
				this.info("rollback");
			}
		});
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
	public void setDataSource(final DataSource dataSource) {
		this.dataSource = dataSource;
	}

	/**
	 * @return the dialect
	 */
	public Dialect getDialect(Connection connection) {
		return DialectResolver.getInstance().getDialect(connection);
	}

	protected String getCurrentCatalogName(final Connection connection) throws SQLException {
		return getDialect(connection).getCatalogReader().getCurrentCatalogName(connection);
	}

	protected String getCurrentSchemaName(final Connection connection) throws SQLException {
		return getDialect(connection).getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
	}

	/**
	 * @param releaseConnectionAndCloseDataSourceHandler the
	 *                                                   releaseConnectionAndCloseDataSourceHandler
	 *                                                   to set
	 */
	public void setReleaseConnectionAndCloseDataSourceHandler(
			ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler) {
		this.releaseConnectionAndCloseDataSourceHandler = releaseConnectionAndCloseDataSourceHandler;
	}

	/**
	 * @return the handler that releases a connection and closes the DataSource
	 */
	protected ReleaseConnectionHandler getReleaseConnectionAndCloseDataSourceHandler() {
		return releaseConnectionAndCloseDataSourceHandler != null ? releaseConnectionAndCloseDataSourceHandler
				: SqlappConfig.getDefault().getReleaseConnectionAndCloseDataSourceHandler();
	}

	/**
	 * @return the handler that releases a connection
	 */
	protected ReleaseConnectionHandler getReleaseConnectionHandler() {
		return releaseConnectionHandler != null ? releaseConnectionHandler
				: SqlappConfig.getDefault().getReleaseConnectionHandler();
	}

	/**
	 * @param releaseConnectionHandler the releaseConnectionHandler to set
	 */
	public void setReleaseConnectionHandler(ReleaseConnectionHandler releaseConnectionHandler) {
		this.releaseConnectionHandler = releaseConnectionHandler;
	}

	protected SQLConsumer<Connection> getCommitHandler() {
		return commitHandler != null ? commitHandler : SqlappConfig.getDefault().getCommitHandler();
	}

	/**
	 * @param commitHandler the commitHandler to set
	 */
	public void setCommitHandler(SQLConsumer<Connection> commitHandler) {
		this.commitHandler = commitHandler;
	}

	protected SQLConsumer<Connection> getLastCommitHandler() {
		return lastCommitHandler != null ? lastCommitHandler : SqlappConfig.getDefault().getLastCommitHandler();
	}

	/**
	 * @param lastCommitHandler the commitHandler to set
	 */
	public void setLastCommitHandler(SQLConsumer<Connection> lastCommitHandler) {
		this.lastCommitHandler = lastCommitHandler;
	}

	protected SQLConsumer<Connection> getRollbackHandler() {
		return rollbackHandler != null ? rollbackHandler : SqlappConfig.getDefault().getRollbackHandler();
	}

	/**
	 * @param rollbackHandler the rollbackHandler to set
	 */
	public void setRollbackHandler(SQLConsumer<Connection> rollbackHandler) {
		this.rollbackHandler = rollbackHandler;
	}

	/**
	 * @return the closeDataSource
	 */
	public boolean isCloseDataSource() {
		return closeDataSource;
	}

	/**
	 * @param closeDataSource the closeDataSource to set
	 */
	public void setCloseDataSource(boolean closeDataSource) {
		this.closeDataSource = closeDataSource;
	}

	public boolean isCommitLogEnabled() {
		return commitLogEnabled;
	}

	public void setCommitLogEnabled(boolean commitLogEnabled) {
		this.commitLogEnabled = commitLogEnabled;
	}

}
