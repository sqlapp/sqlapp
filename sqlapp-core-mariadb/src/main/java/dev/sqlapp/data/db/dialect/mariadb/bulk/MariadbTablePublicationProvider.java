/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.bulk;

import static dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_61;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;
import dev.sqlapp.util.MessageDigests;

/** Per-table atomic exchanges, with optimistic identity/DDL guards and cooperative locks. */
public final class MariadbTablePublicationProvider implements TablePublicationProvider {
	@Override public boolean supports(final Dialect dialect) { return dialect instanceof Mariadb10_61; }

	private record Session(boolean fold, String grantee) { }

	private Session session(final Connection connection) throws SQLException {
		if (!connection.getAutoCommit()) throw new IllegalArgumentException("TABLE_REPLACE requires auto-commit and no active transaction");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT VERSION(), @@lower_case_table_names, CURRENT_USER(), @@in_transaction")) {
			if (!rows.next()) throw new SQLException("Cannot read MariaDB publication session");
			final String version = rows.getString(1);
			final var match = Pattern.compile("^(?:5\\.5\\.5-)?(\\d+)\\.(\\d+)\\.(\\d+)").matcher(version);
			if (!version.contains("MariaDB") || !match.find()) throw new IllegalArgumentException("TABLE_REPLACE requires MariaDB 10.6.1 or later");
			final int major = Integer.parseInt(match.group(1)), minor = Integer.parseInt(match.group(2)), patch = Integer.parseInt(match.group(3));
			if (major < 10 || major == 10 && (minor < 6 || minor == 6 && patch < 1))
				throw new IllegalArgumentException("TABLE_REPLACE requires MariaDB 10.6.1 or later");
			if (rows.getInt(4) != 0) throw new IllegalArgumentException("TABLE_REPLACE refuses an active transaction");
			final String account = rows.getString(3);
			final int at = account.lastIndexOf('@');
			if (at < 0) throw new SQLException("Cannot resolve publication account identity");
			return new Session(rows.getInt(2) != 0,"'"+account.substring(0,at)+"'@'"+account.substring(at+1)+"'");
		}
	}

	private static String identifier(final String value) {
		if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || value.codePointCount(0,value.length()) > 64)
			throw new IllegalArgumentException("TABLE_REPLACE requires resolved nonblank schema/table identifiers of at most 64 characters without NUL");
		return "`"+value.replace("`","``")+"`";
	}
	private static String name(final Table table) { return identifier(table.getSchemaName())+"."+identifier(table.getName()); }
	private static String key(final Table table, final Session session) {
		final String id = identity(table); return session.fold ? id.toLowerCase(Locale.ROOT) : id;
	}
	private static String marks(final int size) { return String.join(",",Collections.nCopies(size,"?")); }
	static String dictionaryName(final String value) {
		final var result = new StringBuilder();
		value.codePoints().forEach(c -> {
			if (c < 128 && (Character.isLetterOrDigit(c) || c=='_')) result.appendCodePoint(c);
			else result.append('@').append(String.format(Locale.ROOT,"%04x",c));
		});
		return result.toString();
	}

	@Override public Map<String,Snapshot> inspect(final Connection connection, final List<Table> tables) throws SQLException {
		final var session = session(connection);
		if (tables.isEmpty()) return Map.of();
		final var requested = new LinkedHashMap<String,Table>();
		for (final var table : tables) {
			name(table);
			if (requested.putIfAbsent(key(table,session),table) != null) throw new IllegalArgumentException("Duplicate physical table in TABLE_REPLACE inspection");
		}
		requireVisibility(connection,session,tables);
		final var actual = new LinkedHashMap<String,Table>();
		final String filter = String.join(" OR ",Collections.nCopies(tables.size(),"(TABLE_SCHEMA=? AND TABLE_NAME=?)"));
		try (var statement = connection.prepareStatement("SELECT TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE,ENGINE,CREATE_OPTIONS FROM information_schema.TABLES WHERE "+filter)) {
			int i=1; for (final var table : tables) { statement.setString(i++,table.getSchemaName()); statement.setString(i++,table.getName()); }
			try (var rows = statement.executeQuery()) { while (rows.next()) {
				final var table = new Table(rows.getString(2)).setSchemaName(rows.getString(1));
				final String k = key(table,session);
				if (!requested.containsKey(k)) continue;
				if (!"BASE TABLE".equals(rows.getString(3)) || !"InnoDB".equalsIgnoreCase(rows.getString(4))
						|| Objects.toString(rows.getString(5),"").toLowerCase(Locale.ROOT).contains("partitioned"))
					throw new IllegalArgumentException("TABLE_REPLACE requires permanent, unpartitioned InnoDB tables: "+name(table));
				if (actual.putIfAbsent(k,table) != null) throw new IllegalArgumentException("Temporary or ambiguous table shadows publication object");
			} }
		}
		if (actual.isEmpty()) return Map.of();
		final var paths = new LinkedHashMap<String,String>();
		for (final var entry : actual.entrySet()) paths.put(dictionaryName(entry.getValue().getSchemaName())+"/"+dictionaryName(entry.getValue().getName()),entry.getKey());
		final var ids = new HashMap<String,String>();
		try (var statement = connection.prepareStatement("SELECT NAME,TABLE_ID FROM information_schema.INNODB_SYS_TABLES WHERE NAME IN ("+marks(paths.size())+")")) {
			int i=1; for (final String path : paths.keySet()) statement.setString(i++,path);
			try (var rows = statement.executeQuery()) { while (rows.next()) {
				final String k = paths.get(rows.getString(1));
				if (k != null && ids.putIfAbsent(k,rows.getString(2)) != null) throw new SQLException("Ambiguous InnoDB table identity");
			} }
		}
		try (var statement = connection.prepareStatement("SELECT FOR_NAME,REF_NAME FROM information_schema.INNODB_SYS_FOREIGN WHERE BINARY FOR_NAME IN ("+marks(paths.size())+") OR BINARY REF_NAME IN ("+marks(paths.size())+")")) {
			int i=1; for (int repeat=0; repeat<2; repeat++) for (final String path : paths.keySet()) statement.setString(i++,path);
			try (var rows = statement.executeQuery()) { if (rows.next()) throw new IllegalArgumentException("TABLE_REPLACE does not support incoming or outgoing foreign keys"); }
		}
		final String triggerFilter = String.join(" OR ",Collections.nCopies(actual.size(),"(BINARY EVENT_OBJECT_SCHEMA=BINARY ? AND BINARY EVENT_OBJECT_TABLE=BINARY ?)"));
		try (var statement = connection.prepareStatement("SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE "+triggerFilter)) {
			int i=1; for (final var table : actual.values()) { statement.setString(i++,table.getSchemaName()); statement.setString(i++,table.getName()); }
			try (var rows = statement.executeQuery()) { if (rows.next()) throw new IllegalArgumentException("TABLE_REPLACE does not support triggers"); }
		}
		final var result = new LinkedHashMap<String,Snapshot>();
		for (final var entry : actual.entrySet()) {
			final String id = ids.get(entry.getKey());
			if (id == null) throw new IllegalArgumentException("Cannot establish InnoDB object identity for "+name(entry.getValue()));
			// SHOW CREATE is per object: MariaDB has no bulk equivalent that includes
			// complete engine options AND reveals temporary-table shadowing before 11.2.
			try (var statement = connection.createStatement(); var rows = statement.executeQuery("SET STATEMENT sql_quote_show_create=1, sql_mode='' FOR SHOW CREATE TABLE "+name(entry.getValue()))) {
				if (!rows.next()) throw new SQLException("Missing table definition");
				result.put(identity(requested.get(entry.getKey())),new Snapshot(id,fingerprint(rows.getString(2),entry.getValue().getName())));
			}
		}
		return Map.copyOf(result);
	}

	private static void requireVisibility(final Connection connection, final Session session, final List<Table> tables) throws SQLException {
		final var grants = new HashSet<String>();
		for (final String level : List.of("USER","SCHEMA","TABLE")) {
			final String columns = level.equals("USER") ? "NULL,NULL" : level.equals("SCHEMA") ? "TABLE_SCHEMA,NULL" : "TABLE_SCHEMA,TABLE_NAME";
			try (var statement = connection.prepareStatement("SELECT "+columns+",PRIVILEGE_TYPE FROM information_schema."+level+"_PRIVILEGES WHERE BINARY GRANTEE=BINARY ? AND PRIVILEGE_TYPE IN ('SELECT','TRIGGER')")) {
				statement.setString(1,session.grantee);
				try (var rows = statement.executeQuery()) { while (rows.next()) grants.add(grant(rows.getString(1),rows.getString(2),rows.getString(3),session)); }
			}
		}
		for (final var table : tables) for (final String privilege : List.of("SELECT","TRIGGER")) {
			if (!grants.contains(grant(null,null,privilege,session)) && !grants.contains(grant(table.getSchemaName(),null,privilege,session))
					&& !grants.contains(grant(table.getSchemaName(),table.getName(),privilege,session)))
				throw new IllegalArgumentException("TABLE_REPLACE needs directly granted SELECT and TRIGGER metadata visibility; role-only grants cannot be established: "+name(table));
		}
	}
	private static String grant(final String schema, final String table, final String privilege, final Session session) {
		final String s=schema==null ? "N" : "S"+schema.length()+":"+schema;
		final String t=table==null ? "N" : "T"+table.length()+":"+table;
		final String id=s+t+":"+privilege;
		return session.fold ? id.toLowerCase(Locale.ROOT) : id;
	}

	static String fingerprint(final String ddl, final String table) {
		final String prefix="CREATE TABLE "+identifier(table);
		if (ddl == null || !ddl.startsWith(prefix+" ")) throw new IllegalArgumentException("Cannot fingerprint a temporary or noncanonical table definition");
		final var normalized = new StringBuilder("CREATE TABLE `__sqlapp_table__`");
		for (int i=prefix.length(); i<ddl.length();) {
			final char ch=ddl.charAt(i);
			if (ch=='\'' || ch=='`' || ch=='"') {
				final char quote=ch; normalized.append(ch); i++;
				while (i<ddl.length()) {
					final char q=ddl.charAt(i++); normalized.append(q);
					if (q=='\\' && quote!='`' && i<ddl.length()) normalized.append(ddl.charAt(i++));
					else if (q==quote) { if (i<ddl.length() && ddl.charAt(i)==quote) normalized.append(ddl.charAt(i++)); else break; }
				}
			} else if (ddl.startsWith(" AUTO_INCREMENT=",i)) {
				i+=" AUTO_INCREMENT=".length();
				if (i>=ddl.length() || !Character.isDigit(ddl.charAt(i))) throw new IllegalArgumentException("Invalid table counter definition");
				while (i<ddl.length() && Character.isDigit(ddl.charAt(i))) i++;
			} else { normalized.append(ch); i++; }
		}
		return "sha256:"+MessageDigests.SHA256.checksumAsString(normalized.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static void pair(final Connection connection, final Table target, final Table stage) throws SQLException {
		name(target); name(stage); final var session=new MariadbTablePublicationProvider().session(connection);
		if (!(session.fold ? target.getSchemaName().equalsIgnoreCase(stage.getSchemaName()) : target.getSchemaName().equals(stage.getSchemaName())) || key(target,session).equals(key(stage,session)))
			throw new IllegalArgumentException("TABLE_REPLACE requires distinct target/stage names in the same schema");
	}

	@Override public void createStage(final Connection connection, final Table target, final Table stage) throws SQLException {
		pair(connection,target,stage);
		try (var locks=locks(connection,List.of(target,stage))) {
			final var before=inspect(connection,List.of(target,stage));
			if (before.get(identity(target))==null || before.containsKey(identity(stage))) throw new IllegalStateException("Missing target or occupied stage; review TABLE_REPLACE again");
			execute(connection,"CREATE TABLE "+name(stage)+" LIKE "+name(target));
			final var after=inspect(connection,List.of(target,stage));
			if (!before.get(identity(target)).equals(after.get(identity(target))) || after.get(identity(stage))==null
					|| !before.get(identity(target)).structureFingerprint().equals(after.get(identity(stage)).structureFingerprint()))
				throw new SQLException("Stage creation outcome or structure changed; inspect retained tables");
		}
	}

	@Override public void publish(final Connection connection, final Table target, final Table stage, final Snapshot expectedTarget, final Snapshot expectedStage) throws SQLException {
		pair(connection,target,stage);
		if (expectedTarget==null || expectedStage==null || expectedTarget.objectId().equals(expectedStage.objectId())
				|| !expectedTarget.structureFingerprint().equals(expectedStage.structureFingerprint())) throw new IllegalArgumentException("Publication needs distinct identities with identical structures");
		try (var locks=locks(connection,List.of(target,stage))) {
			final var before=inspect(connection,List.of(target,stage));
			if (!expectedTarget.equals(before.get(identity(target))) || !expectedStage.equals(before.get(identity(stage)))) throw new IllegalStateException("Table identity/structure changed before publication");
			final var temporary=new Table("SQLAPP_SWAP_"+UUID.randomUUID().toString().replace("-","")).setSchemaName(target.getSchemaName());
			execute(connection,"RENAME TABLE "+name(target)+" TO "+name(temporary)+", "+name(stage)+" TO "+name(target)+", "+name(temporary)+" TO "+name(stage));
			final var after=inspect(connection,List.of(target,stage));
			if (!expectedStage.equals(after.get(identity(target))) || !expectedTarget.equals(after.get(identity(stage)))) throw new SQLException("Publication outcome is uncertain; inspect retained names and InnoDB IDs");
		}
	}

	@Override public void dropStage(final Connection connection, final Table stage, final String expectedObjectId) throws SQLException {
		name(stage); session(connection);
		if (expectedObjectId==null || expectedObjectId.isBlank()) throw new IllegalArgumentException("Stage cleanup needs its recorded object ID");
		try (var locks=locks(connection,List.of(stage))) {
			final var actual=inspect(connection,List.of(stage)).get(identity(stage));
			if (actual==null) return;
			if (!expectedObjectId.equals(actual.objectId())) throw new IllegalStateException("Stage identity changed; refusing cleanup");
			execute(connection,"DROP TABLE "+name(stage));
		}
	}
	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement=connection.createStatement()) { statement.execute("SET STATEMENT lock_wait_timeout=5 FOR "+sql); }
	}

	private Locks locks(final Connection connection, final List<Table> tables) throws SQLException {
		final var session=session(connection); final var acquired=new ArrayList<String>();
		try {
			for (final String id : tables.stream().map(t -> key(t,session)).distinct().sorted().toList()) {
				final String lock="sqlapp.pub."+MessageDigests.SHA256.checksumAsString(id.getBytes(StandardCharsets.UTF_8)).substring(0,48);
				try (var statement=connection.prepareStatement("SELECT GET_LOCK(?,0)")) {
					statement.setString(1,lock); try (var rows=statement.executeQuery()) { if (!rows.next() || rows.getInt(1)!=1) throw new SQLException("TABLE_REPLACE is busy; no publication was attempted"); }
				}
				acquired.add(lock);
			}
			return new Locks(connection,acquired);
		} catch (SQLException failure) { try { new Locks(connection,acquired).close(); } catch (SQLException close) { failure.addSuppressed(close); } throw failure; }
	}
	private record Locks(Connection connection, List<String> names) implements AutoCloseable {
		@Override public void close() throws SQLException {
			SQLException failure=null;
			for (int i=names.size()-1; i>=0; i--) try (var statement=connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
				statement.setString(1,names.get(i)); try (var rows=statement.executeQuery()) { if (!rows.next() || rows.getInt(1)!=1) throw new SQLException("Cannot release publication lock"); }
			} catch (SQLException e) { if (failure==null) failure=e; else failure.addSuppressed(e); }
			if (failure!=null) throw failure;
		}
	}
}
