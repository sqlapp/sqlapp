/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableLink;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE LINKED TABLE. The password is never read from a database, so a link with
 * a user needs it from the caller; the SQL contains it in plain text.
 */
public class H2CreateTableLinkFactory extends SimpleSqlFactory<TableLink, H2SqlBuilder> {
	/** Options after the arguments, for example {@code READONLY}. */
	public static final String OPTIONS = "h2.linkOptions";
	/** Schema of the table in the other database. */
	public static final String SCHEMA = "h2.linkSchema";

	private static final Pattern OPTIONS_PATTERN = Pattern
			.compile("(EMIT UPDATES|READONLY)?( ?FETCH_SIZE \\d+)?( ?AUTOCOMMIT (ON|OFF))?");

	@Override
	public List<SqlOperation> createSql(TableLink link) {
		if (CommonUtils.isEmpty(link.getName()) || CommonUtils.isEmpty(link.getDataSource())
				|| CommonUtils.isEmpty(link.getTableName()))
			throw new IllegalArgumentException(
					"H2 CREATE LINKED TABLE requires the name, dataSource (JDBC URL) and tableName: " + link.getName());
		String user = link.getUserId() == null ? "" : link.getUserId();
		if (!user.isEmpty() && link.getPassword() == null || link.isPasswordEncrypted())
			throw new IllegalArgumentException("H2 CREATE LINKED TABLE requires the plain-text password of the user "
					+ user + "; set it with TableLink.setPassword (empty for none): " + link.getName());
		String options = link.getSpecifics().get(OPTIONS);
		if (options != null && !OPTIONS_PATTERN.matcher(options).matches())
			throw new IllegalArgumentException("Unsupported " + OPTIONS + " of " + link.getName() + ": " + options);
		var builder = createSqlBuilder(getDialect());
		builder._add("CREATE LINKED TABLE ").name(link, getOptions().isDecorateSchemaName())._add("(");
		builder.sqlChar(link.getDriverClassName() == null ? "" : link.getDriverClassName())._add(", ");
		builder.sqlChar(link.getDataSource())._add(", ");
		builder.sqlChar(user)._add(", ");
		builder.sqlChar(link.getPassword() == null ? "" : link.getPassword())._add(", ");
		if (!CommonUtils.isEmpty(link.getSpecifics().get(SCHEMA)))
			builder.sqlChar(link.getSpecifics().get(SCHEMA))._add(", ");
		builder.sqlChar(link.getTableName())._add(")");
		if (!CommonUtils.isEmpty(options))
			builder._add(" ")._add(options);
		var result = new ArrayList<SqlOperation>();
		addSql(result, builder, SqlType.CREATE, link);
		if (link.getRemarks() != null)
			result.addAll(getSqlFactoryRegistry().createSql(link, SqlType.SET_COMMENT));
		return result;
	}
}
