/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Refuses to load into a database on a host that the project did not allow.
 */
final class AllowedHosts {

	static final String PROPERTY = "sqlapp.dbtest.allowedHosts";
	static final String ENVIRONMENT = "SQLAPP_DBTEST_ALLOWED_HOSTS";
	static final String FILE = "sqlapp-dbtest.properties";

	/** Sub-protocols that only open a local file or memory. */
	private static final Set<String> EMBEDDED = Set.of("sqlite", "ucanaccess");

	/** Host entries inside descriptors and properties. */
	private static final Pattern HOST_ENTRY = Pattern
			.compile("(?i)(?:^|[(,;?&\\s])(?:host|pghost|serverName|failoverPartner)\\s*=\\s*([^(),;&\\s]*)");

	private static final Pattern SERVICE_ENTRY = Pattern.compile("(?i)[?&]service=([^&]*)");

	private AllowedHosts() {
	}

	static void check(final String url) {
		final Set<String> hosts = hosts(url);
		if (hosts.isEmpty() && isEmbedded(url)) {
			return;
		}
		final List<String> allowed = allowed(System.getProperty(PROPERTY), System.getenv(ENVIRONMENT));
		check(hosts, allowed);
	}

	static void check(final Set<String> hosts, final List<String> allowed) {
		if (hosts.isEmpty()) {
			throw new DbTestException("The database host cannot be determined from the JDBC URL of the connection,"
					+ " so nothing was loaded");
		}
		final List<String> refused = hosts.stream()
				.filter(host -> !isLoopback(host) && allowed.stream().noneMatch(host::equalsIgnoreCase)).toList();
		if (!refused.isEmpty()) {
			throw new DbTestException("Loading test data can delete all rows of a table, and the database host "
					+ String.join(", ", refused) + " is not allowed. Nothing was changed. If this is a test database, set "
					+ PROPERTY + "=" + String.join(",", refused) + " in " + FILE
					+ " at the root of the test classpath, as a system property, or in the environment variable "
					+ ENVIRONMENT);
		}
	}

	/** The first source that is present wins. */
	static List<String> allowed(final String property, final String environment) {
		if (property != null) {
			return parse(property);
		}
		if (environment != null) {
			return parse(environment);
		}
		ClassLoader loader = Thread.currentThread().getContextClassLoader();
		if (loader == null) {
			loader = AllowedHosts.class.getClassLoader();
		}
		try (InputStream in = loader.getResourceAsStream(FILE)) {
			if (in == null) {
				return List.of();
			}
			final Properties properties = new Properties();
			properties.load(in);
			return parse(properties.getProperty(PROPERTY, ""));
		} catch (final IOException e) {
			throw new DbTestException("Cannot read " + FILE, e);
		}
	}

	private static List<String> parse(final String text) {
		final List<String> names = new ArrayList<>();
		for (final String part : text.split(",")) {
			final String name = part.strip();
			if (name.contains("*")) {
				throw new DbTestException("Wildcards are not supported in " + PROPERTY + ": " + name);
			}
			if (!name.isEmpty()) {
				names.add(name);
			}
		}
		return names;
	}

	static boolean isLoopback(final String host) {
		final String name = host.toLowerCase(Locale.ROOT);
		return name.equals("localhost") || name.matches("127(\\.\\d{1,3}){3}") || name.equals("::1")
				|| name.equals("0:0:0:0:0:0:0:1") || name.equals("(local)") || name.equals(".");
	}

	static boolean isEmbedded(final String url) {
		if (url == null) {
			return false;
		}
		final String text = url.toLowerCase(Locale.ROOT);
		final String[] parts = text.split(":", 3);
		if (parts.length < 3 || !parts[0].equals("jdbc")) {
			return false;
		}
		final String rest = parts[2];
		return switch (parts[1]) {
		case "h2" -> !rest.startsWith("tcp:") && !rest.startsWith("ssl:");
		case "hsqldb" -> !rest.startsWith("hsql") && !rest.startsWith("http");
		// MotherDuck is the remote service of DuckDB.
		case "duckdb" -> !rest.startsWith("md:") && !rest.startsWith("motherduck:");
		case "firebirdsql", "firebird" -> rest.startsWith("embedded:");
		default -> EMBEDDED.contains(parts[1]);
		};
	}

	/**
	 * Every host in the URL, or the alias that stands for one. Empty for an embedded
	 * database and when nothing can be determined.
	 */
	static Set<String> hosts(final String url) {
		final Set<String> hosts = new LinkedHashSet<>();
		if (url == null || isEmbedded(url) || !url.regionMatches(true, 0, "jdbc:", 0, 5)) {
			return hosts;
		}
		final String text = url.substring(5);
		final int colon = text.indexOf(':');
		if (colon < 0) {
			return hosts;
		}
		final String protocol = text.substring(0, colon).toLowerCase(Locale.ROOT);
		String rest = text.substring(colon + 1);
		final Matcher entries = HOST_ENTRY.matcher(rest);
		while (entries.find()) {
			add(hosts, entries.group(1));
		}
		final Matcher service = SERVICE_ENTRY.matcher(rest);
		if (protocol.equals("postgresql") && service.find()) {
			hosts.add(service.group(1));
			return hosts;
		}
		if (protocol.equals("oracle")) {
			oracle(rest, hosts);
			return hosts;
		}
		final int slashes = rest.indexOf("//");
		if (slashes >= 0) {
			authority(rest.substring(slashes + 2), protocol, hosts);
			return hosts;
		}
		if (!hosts.isEmpty()) {
			return hosts;
		}
		if (protocol.equals("postgresql")) {
			// jdbc:postgresql:database uses the local server.
			hosts.add("localhost");
			return hosts;
		}
		if (protocol.equals("sybase") && rest.regionMatches(true, 0, "Tds:", 0, 4)) {
			rest = rest.substring(4);
		}
		// Forms without slashes, such as an alias of a client configuration.
		for (final String part : cut(rest, "?;").split(",")) {
			addAlias(hosts, part);
		}
		return hosts;
	}

	private static void oracle(final String rest, final Set<String> hosts) {
		final int at = rest.lastIndexOf('@');
		if (at < 0 || !hosts.isEmpty()) {
			return;
		}
		String target = rest.substring(at + 1);
		if (target.regionMatches(true, 0, "ldap", 0, 4)) {
			// The URL names a directory server, not the database.
			return;
		}
		final int slashes = target.indexOf("//");
		if (slashes >= 0) {
			target = target.substring(slashes + 2);
		}
		for (final String part : cut(target, "/?").split("[,;]")) {
			add(hosts, part);
		}
	}

	private static void authority(final String text, final String protocol, final Set<String> hosts) {
		// SAP HANA separates hosts with semicolons; elsewhere they start the properties.
		final boolean sap = protocol.equals("sap");
		String authority = cut(text, sap ? "/?" : "/?;");
		final int at = authority.lastIndexOf('@');
		if (at >= 0) {
			authority = authority.substring(at + 1);
		}
		if (authority.contains("=")) {
			// The hosts inside the groups were collected already; plain ones can follow.
			authority = authority.replaceAll("(?i)address=", "").replaceAll("\\([^()]*\\)", "");
		}
		if (authority.startsWith("[") && authority.contains(",") && authority.indexOf(']') == authority.length() - 1) {
			authority = authority.substring(1, authority.length() - 1);
		}
		if (authority.isEmpty() && hosts.isEmpty() && text.startsWith("/")) {
			// jdbc:postgresql:///database uses the local server.
			hosts.add("localhost");
		}
		for (final String part : authority.split(sap ? "[,;]" : ",")) {
			add(hosts, part);
		}
	}

	private static String cut(final String text, final String delimiters) {
		for (int i = 0; i < text.length(); i++) {
			if (delimiters.indexOf(text.charAt(i)) >= 0) {
				return text.substring(0, i);
			}
		}
		return text;
	}

	/** Adds a host without its port and SQL Server instance. */
	private static void add(final Set<String> hosts, final String value) {
		String host = value.strip();
		if (host.startsWith("[")) {
			final int end = host.indexOf(']');
			host = end < 0 ? host.substring(1) : host.substring(1, end);
		} else if (host.indexOf(':') == host.lastIndexOf(':') && host.indexOf(':') >= 0) {
			host = host.substring(0, host.indexOf(':'));
		} else if (host.matches("[^:]+:\\d+:[^:]+")) {
			// Oracle host:port:sid
			host = host.substring(0, host.indexOf(':'));
		}
		final int instance = host.indexOf('\\');
		if (instance > 0) {
			host = host.substring(0, instance);
		}
		if (!host.isEmpty()) {
			hosts.add(host);
		}
	}

	private static void addAlias(final Set<String> hosts, final String value) {
		final String alias = value.substring(value.lastIndexOf('@') + 1).strip();
		if (alias.startsWith("/")) {
			hosts.add(alias);
		} else {
			add(hosts, cut(alias, "/"));
		}
	}
}
