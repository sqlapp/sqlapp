/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussTableReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres82CreateTableFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AddTableObjectDetailFactory;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * openGauss CREATE TABLE. After the column list it adds, in the order the
 * openGauss grammar requires:
 * <ol>
 * <li>{@code WITH (...)} from {@link OpenGaussTableReader#STORAGE_OPTIONS_SPECIFIC},
 * or from the PostgreSQL {@code fillfactor} specific when there are no storage
 * options</li>
 * <li>{@code TABLESPACE}</li>
 * <li>the partition clause from
 * {@link OpenGaussTableReader#PARTITION_CLAUSE_SPECIFIC}</li>
 * </ol>
 */
public class OpenGaussCreateTableFactory extends Postgres82CreateTableFactory {
	private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
	private static final Pattern PLAIN_VALUE = Pattern.compile("[A-Za-z0-9_.+-]+");

	private static final Pattern CONSTRAINT_NAME = Pattern.compile("\\s*CONSTRAINT\\s+(?:`(?:[^`]|``)*`|\"(?:[^\"]|\"\")*\"|\\S+)\\s+",
			Pattern.CASE_INSENSITIVE);

	/**
	 * In a {@code B} database a constraint name that the server made is left
	 * out, so that the server makes it again: dolphin would write a given name
	 * in lower case (see {@link OpenGaussB#isServerGeneratedName(String)}).
	 */
	@Override
	protected void addConstraintDefinition(final Constraint obj, final PostgresSqlBuilder builder) {
		if (!(getDialect() instanceof OpenGaussB) || !OpenGaussB.isServerGeneratedName(obj.getName())) {
			super.addConstraintDefinition(obj, builder);
			return;
		}
		final AddTableObjectDetailFactory<Constraint, AbstractSqlBuilder<?>> factory = getAddTableObjectDetailOperationFactory(
				obj);
		if (factory == null) {
			return;
		}
		final PostgresSqlBuilder detail = createSqlBuilder(getDialect());
		factory.addObjectDetail(obj, obj.getParent() == null ? null : obj.getParent().getParent(), detail);
		final String text = detail.toString();
		final Matcher name = CONSTRAINT_NAME.matcher(text);
		if (!name.lookingAt()) {
			throw new IllegalStateException("Cannot leave out the name of constraint " + obj.getName() + ": " + text);
		}
		builder.lineBreak().comma()._add(text.substring(name.end()));
	}

	@Override
	protected void addOption(final Table table, final PostgresSqlBuilder builder) {
		final List<String> options = storageOptions(table);
		if (!options.isEmpty()) {
			builder.lineBreak()._add("WITH (")._add(String.join(", ", options))._add(")");
		}
		if (!CommonUtils.isEmpty(table.getTableSpaceName())) {
			builder.lineBreak()._add("TABLESPACE ").name(new TableSpace(table.getTableSpaceName()));
		}
		final String partition = table.getSpecifics().get(OpenGaussTableReader.PARTITION_CLAUSE_SPECIFIC);
		if (!CommonUtils.isEmpty(partition)) {
			builder.lineBreak()._add(partition.strip());
		}
	}

	/**
	 * The {@code key=value} entries for {@code WITH (...)}. A value that is not a
	 * plain word or number is written as a string literal.
	 *
	 * @param table the table
	 * @return the entries, empty when the table has none
	 */
	static List<String> storageOptions(final Table table) {
		final List<String> result = new ArrayList<>();
		final String options = table.getSpecifics().get(OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC);
		if (CommonUtils.isEmpty(options)) {
			final String fillfactor = table.getSpecifics().get("fillfactor");
			if (!CommonUtils.isEmpty(fillfactor)) {
				result.add(option(table, "fillfactor", fillfactor));
			}
			return result;
		}
		for (final String entry : options.split(",")) {
			if (entry.isBlank()) {
				continue;
			}
			final int equals = entry.indexOf('=');
			if (equals <= 0) {
				throw new IllegalArgumentException("Storage option " + entry + " of " + table.getName()
						+ " is not key=value: " + OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC + "=" + options);
			}
			result.add(option(table, entry.substring(0, equals).strip(), entry.substring(equals + 1).strip()));
		}
		return result;
	}

	private static String option(final Table table, final String key, final String value) {
		if (!KEY.matcher(key).matches()) {
			throw new IllegalArgumentException("Invalid storage option name " + key + " of " + table.getName());
		}
		if (PLAIN_VALUE.matcher(value).matches()) {
			return key + "=" + value;
		}
		return key + "='" + value.replace("'", "''") + "'";
	}
}
