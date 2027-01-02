/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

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

/** Node-local server configuration, not connection/session settings. */
public class ClickHouseSettingReader extends SettingReader {
	protected ClickHouseSettingReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		List<Setting> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("settings.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				Setting setting = new Setting(getString(rs, "name"));
				setting.setValue(getString(rs, "value"));
				setting.setRemarks(getString(rs, "description"));
				setting.getSpecifics().put("clickhouse.source", "system.server_settings");
				setting.getSpecifics().put("clickhouse.type", getString(rs, "type"));
				// changed means configured in config.xml, not unequal to the default.
				setting.getSpecifics().put("clickhouse.changed", getString(rs, "changed"));
				result.add(setting);
			}
		});
		return result;
	}
}
