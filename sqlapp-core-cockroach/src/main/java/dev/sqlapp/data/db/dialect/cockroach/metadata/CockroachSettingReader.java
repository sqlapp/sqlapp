/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Setting;

/** Reads CockroachDB session and server settings from {@code pg_catalog.pg_settings}. */
public class CockroachSettingReader extends SettingReader {
	public CockroachSettingReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Setting> result = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT name, setting, short_desc FROM pg_catalog.pg_settings ORDER BY name")) {
			while (rows.next()) {
				final String name = rows.getString(1);
				if (!CockroachMetadata.matches(context, "settingName", name)) {
					continue;
				}
				final Setting setting = new Setting(name);
				setting.setValue(rows.getString(2));
				setting.setRemarks(rows.getString(3));
				result.add(setting);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB settings", e);
		}
		return result;
	}
}
