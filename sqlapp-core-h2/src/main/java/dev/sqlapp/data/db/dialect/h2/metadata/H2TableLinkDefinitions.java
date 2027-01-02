/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.sqlapp.data.db.dialect.h2.sql.H2CreateTableLinkFactory;
import dev.sqlapp.data.schemas.TableLink;

/**
 * Fills table links from {@code CREATE LINKED TABLE} statements. The statement
 * holds the password in plain text: it is skipped, and the statement is neither
 * kept nor logged.
 */
final class H2TableLinkDefinitions {
	private static final Logger logger = LogManager.getLogger(H2TableLinkDefinitions.class);

	private static final String NAME = "(\"(?:[^\"]|\"\")*\"|[^\\s.\"(]+)";
	private static final String TEXT = "(?:U&)?'(?:[^']|'')*'";
	private static final Pattern LINK = Pattern.compile("CREATE\\s+(?:FORCE\\s+)?LINKED\\s+TABLE\\s+" + NAME + "\\."
			+ NAME + "(?:\\s+COMMENT\\s+" + TEXT + ")?\\s*\\((" + TEXT + "(?:\\s*,\\s*" + TEXT + "){4,5})\\)([^/]*).*",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	private static final Pattern ARGUMENT = Pattern.compile(TEXT, Pattern.CASE_INSENSITIVE);
	private static final Pattern ESCAPE = Pattern.compile("\\\\(\\\\|\\+[0-9a-fA-F]{6}|[0-9a-fA-F]{4})");

	private H2TableLinkDefinitions() {
	}

	/**
	 * H2 2.x has no catalog column with the definition; only SCRIPT shows it, to
	 * administrators. One SCRIPT without data serves all links. Other users get the
	 * names of the links only.
	 */
	static void readFromScript(final Connection connection, final List<TableLink> links) {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SCRIPT NODATA NOPASSWORDS NOSETTINGS")) {
			while (rows.next()) {
				final String sql = rows.getString(1);
				final Matcher matcher = sql == null ? null : LINK.matcher(sql.strip());
				if (matcher == null || !matcher.matches()) {
					continue;
				}
				for (final TableLink link : links) {
					if (unquote(matcher.group(1)).equals(link.getSchemaName())
							&& unquote(matcher.group(2)).equals(link.getName())) {
						apply(link, matcher);
					}
				}
			}
		} catch (final SQLException e) {
			logger.warn("The definitions of the linked tables could not be read; only their names are known. {}",
					e.getMessage());
		}
	}

	static void apply(final TableLink link, final String definition) {
		final Matcher matcher = definition == null ? null : LINK.matcher(definition.strip());
		if (matcher != null && matcher.matches()) {
			apply(link, matcher);
		}
	}

	private static void apply(final TableLink link, final Matcher matcher) {
		final List<String> arguments = new ArrayList<>();
		final Matcher argument = ARGUMENT.matcher(matcher.group(3));
		while (argument.find()) {
			arguments.add(argument.group());
		}
		link.setDriverClassName(text(arguments.get(0)));
		link.setDataSource(text(arguments.get(1)));
		link.setUserId(text(arguments.get(2)));
		// arguments.get(3) is the password.
		if (arguments.size() == 6) {
			link.getSpecifics().put(H2CreateTableLinkFactory.SCHEMA, text(arguments.get(4)));
		}
		link.setTableName(text(arguments.getLast()));
		final String options = matcher.group(4).replace(';', ' ').strip().replaceAll("\\s+", " ");
		if (!options.isEmpty()) {
			link.getSpecifics().put(H2CreateTableLinkFactory.OPTIONS, options);
		}
	}

	private static String unquote(final String name) {
		return name.startsWith("\"") ? name.substring(1, name.length() - 1).replace("\"\"", "\"") : name;
	}

	/** H2 writes text with other than ASCII characters as {@code U&'\\3042'}. */
	private static String text(final String literal) {
		final String value = literal.substring(literal.indexOf('\'') + 1, literal.length() - 1).replace("''", "'");
		if (literal.startsWith("'")) {
			return value;
		}
		return ESCAPE.matcher(value).replaceAll(match -> {
			final String code = match.group(1);
			return Matcher.quoteReplacement(code.equals("\\") ? code
					: Character.toString(Integer.parseInt(code.startsWith("+") ? code.substring(1) : code, 16)));
		});
	}
}
