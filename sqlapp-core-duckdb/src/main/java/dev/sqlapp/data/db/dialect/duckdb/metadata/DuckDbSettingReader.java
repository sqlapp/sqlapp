/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.metadata;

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
 * Reads the current values of {@code duckdb_settings()}. Settings that hold
 * credentials of extensions, such as {@code s3_secret_access_key}, are left out.
 */
public class DuckDbSettingReader extends SettingReader {

	protected DuckDbSettingReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Setting> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("settings.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Setting setting = new Setting(getString(rs, "name"));
				setting.setValue(rs.getString("value"));
				setting.setRemarks(getString(rs, "description"));
				result.add(setting);
			}
		});
		return result;
	}
}
