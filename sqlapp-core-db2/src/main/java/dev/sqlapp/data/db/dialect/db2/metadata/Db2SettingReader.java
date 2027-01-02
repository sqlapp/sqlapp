/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Setting;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * The database configuration ({@code db.}) of the connected member and the database
 * manager configuration ({@code dbm.}). Some names exist in both.
 * The query leaves out the instance rows without a name that Db2 12.1 returns.
 */
public class Db2SettingReader extends SettingReader {
	/** Specific: how Db2 sets the value, {@code AUTOMATIC} or {@code COMPUTED}. */
	public static final String VALUE_FLAGS = "VALUE_FLAGS";
	/** Specific: the value after the next restart, when it is another one. */
	public static final String DEFERRED_VALUE = "DEFERRED_VALUE";

	protected Db2SettingReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Setting> result = new ArrayList<>();
		try {
			execute(connection, getSqlNodeCache().getString("settings.sql"), context, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(ExResultSet rs) throws SQLException {
					result.add(createSetting(rs));
				}
			});
		} catch (RuntimeException e) {
			if (!isMissingPrivilege(e)) {
				throw e;
			}
			logger.warn("The Db2 settings are not read: SELECT on SYSIBMADM.DBCFG and SYSIBMADM.DBMCFG is missing. {}",
					e.getMessage());
		}
		return result;
	}

	private Setting createSetting(ExResultSet rs) throws SQLException {
		String value = rs.getString("VALUE");
		String deferred = rs.getString("DEFERRED_VALUE");
		String flags = rs.getString("VALUE_FLAGS");
		Setting setting = new Setting(rs.getString("NAME").strip()).setValue(value);
		if (flags != null && !"NONE".equals(flags.strip())) {
			setSpecifics(VALUE_FLAGS, flags.strip(), setting);
		}
		if (deferred != null && !deferred.equals(value)) {
			setSpecifics(DEFERRED_VALUE, deferred, setting);
		}
		return setting;
	}

	private static boolean isMissingPrivilege(Throwable e) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sql && "42501".equals(sql.getSQLState())) {
				return true;
			}
		}
		return false;
	}
}
