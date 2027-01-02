/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.metadata;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Setting;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Read-only IBM i system values; uses columns available before 7.4. */
public class Db2ISettingReader extends SettingReader {
	private static final Set<String> AUDIT_VALUES = Set.of("QAUDCTL", "QAUDENDACN", "QAUDFRCLVL", "QAUDLVL",
			"QAUDLVL2", "QCRTOBJAUD");

	public Db2ISettingReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<Setting>();
		execute(connection, getSqlNodeCache().getString("settings.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String name = rs.getString("SYSTEM_VALUE_NAME");
				if (name == null || name.isBlank())
					throw new SQLException("SYSTEM_VALUE_INFO returned a system value without a name.");
				name = name.strip();
				String character = rs.getString("CURRENT_CHARACTER_VALUE");
				BigDecimal numeric = rs.getBigDecimal("CURRENT_NUMERIC_VALUE");
				String raw = character != null ? character : numeric == null ? null : numeric.toPlainString();
				boolean unavailable = raw == null || character != null && "*NOTAVL".equals(character.strip())
						|| character == null && numeric != null && numeric.compareTo(BigDecimal.ONE.negate()) == 0
								&& AUDIT_VALUES.contains(name);
				var setting = new Setting(name).setDisplayValue(raw);
				if (unavailable)
					setting.setRemarks("System value unavailable; the caller may lack authority.");
				else
					setting.setValue(raw);
				result.add(setting);
			}
		});
		return result;
	}
}
