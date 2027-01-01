/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.bulk;

import static dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.MySql803;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;
import dev.sqlapp.util.MessageDigests;

/** Per-table atomic exchanges, with optimistic identity/DDL guards and cooperative locks. */
public final class MySqlTablePublicationProvider implements TablePublicationProvider {
	private static final Set<String> SYSTEM_SCHEMAS=Set.of("mysql","information_schema","performance_schema","sys");
	@Override public boolean supports(final Dialect dialect) { return dialect instanceof MySql803 && "MySQL".equalsIgnoreCase(dialect.getProductName()); }

	private record Session(boolean fold, String grantee) { }

	private Session session(final Connection connection) throws SQLException {
		if (!connection.getAutoCommit()) throw new IllegalArgumentException("TABLE_REPLACE requires auto-commit and no active transaction");
		if (!connection.isWrapperFor(com.mysql.cj.jdbc.JdbcConnection.class)) {
			throw new IllegalArgumentException("MySQL TABLE_REPLACE requires Connector/J with JdbcConnection unwrapping to verify native transaction state");
		}
		if (connection.unwrap(com.mysql.cj.jdbc.JdbcConnection.class).getSession().getServerSession().inTransactionOnServer()) {
			throw new IllegalArgumentException("TABLE_REPLACE refuses an active transaction");
		}
		if (!supports(dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(connection))) {
			throw new IllegalArgumentException("TABLE_REPLACE requires MySQL 8.0.3 or later");
		}
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT @@lower_case_table_names, CURRENT_USER(), @@character_set_client, @@character_set_connection")) {
			if (!rows.next()) throw new SQLException("Cannot read MySQL publication session");
			if (!"utf8mb4".equalsIgnoreCase(rows.getString(3)) || !"utf8mb4".equalsIgnoreCase(rows.getString(4))) {
				throw new IllegalArgumentException("MySQL TABLE_REPLACE requires a UTF-8 JDBC connection with utf8mb4 client/connection character sets");
			}
			final String account = rows.getString(2);
			final int at = account.lastIndexOf('@');
			if (at < 0) throw new SQLException("Cannot resolve publication account identity");
			return new Session(rows.getInt(1) != 0,"'"+account.substring(0,at)+"'@'"+account.substring(at+1)+"'");
		}
	}

	private static String identifier(final String value) {
		if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || value.codePointCount(0,value.length()) > 64
				|| !StandardCharsets.UTF_8.newEncoder().canEncode(value) || value.codePoints().anyMatch(c -> c > 0xffff))
			throw new IllegalArgumentException("TABLE_REPLACE requires resolved nonblank schema/table identifiers of at most 64 characters without NUL");
		if (value.codePoints().anyMatch(c -> (Character.isLetter(c) && (c >= 0x00c0 && c <= 0x052f
				|| c >= 0x1e00 && c <= 0x1fff || c >= 0xff21 && c <= 0xff5a))
				|| c >= 0x2160 && c <= 0x217f || c >= 0x24b6 && c <= 0x24e9))
			throw new IllegalArgumentException("TABLE_REPLACE does not yet support compressed case-mapped InnoDB identifiers");
		return "`"+value.replace("`","``")+"`";
	}
	private static String name(final Table table) {
		if (table.getSchemaName()!=null && SYSTEM_SCHEMAS.contains(table.getSchemaName().toLowerCase(Locale.ROOT)))
			throw new IllegalArgumentException("TABLE_REPLACE is limited to user schemas; system schemas cannot be replaced");
		return identifier(table.getSchemaName())+"."+identifier(table.getName());
	}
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
		return result + (value.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]") ? "@@@" : "");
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
		try (var statement = connection.prepareStatement("SELECT NAME,TABLE_ID FROM information_schema.INNODB_TABLES WHERE NAME IN ("+marks(paths.size())+")")) {
			int i=1; for (final String path : paths.keySet()) statement.setString(i++,path);
			try (var rows = statement.executeQuery()) { while (rows.next()) {
				final String k = paths.get(rows.getString(1));
				if (k != null && ids.putIfAbsent(k,rows.getString(2)) != null) throw new SQLException("Ambiguous InnoDB table identity");
			} }
		}
		// INNODB_FOREIGN uses logical names, unlike the filename-encoded INNODB_TABLES.NAME.
		final var foreignNames=actual.values().stream().map(t -> t.getSchemaName()+"/"+t.getName()).toList();
		try (var statement = connection.prepareStatement("SELECT FOR_NAME,REF_NAME FROM information_schema.INNODB_FOREIGN WHERE BINARY FOR_NAME IN ("+marks(foreignNames.size())+") OR BINARY REF_NAME IN ("+marks(foreignNames.size())+")")) {
			int i=1; for (int repeat=0; repeat<2; repeat++) for (final String path : foreignNames) statement.setString(i++,path);
			try (var rows = statement.executeQuery()) { if (rows.next()) throw new IllegalArgumentException("TABLE_REPLACE does not support incoming or outgoing foreign keys"); }
		}
		final String triggerFilter = String.join(" OR ",Collections.nCopies(actual.size(),"(BINARY EVENT_OBJECT_SCHEMA=BINARY ? AND BINARY EVENT_OBJECT_TABLE=BINARY ?)"));
		try (var statement = connection.prepareStatement("SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE "+triggerFilter)) {
			int i=1; for (final var table : actual.values()) { statement.setString(i++,table.getSchemaName()); statement.setString(i++,table.getName()); }
			try (var rows = statement.executeQuery()) { if (rows.next()) throw new IllegalArgumentException("TABLE_REPLACE does not support triggers"); }
		}
		final String checkFilter = String.join(" OR ",Collections.nCopies(actual.size(),"(BINARY TABLE_SCHEMA=BINARY ? AND BINARY TABLE_NAME=BINARY ?)"));
		try (var statement = connection.prepareStatement("SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_TYPE='CHECK' AND ("+checkFilter+")")) {
			int i=1; for (final var table : actual.values()) { statement.setString(i++,table.getSchemaName()); statement.setString(i++,table.getName()); }
			try (var rows = statement.executeQuery()) { if (rows.next()) throw new IllegalArgumentException("MySQL TABLE_REPLACE does not support CHECK constraints: CREATE TABLE LIKE regenerates schema-unique constraint names"); }
		}
		final var result = new LinkedHashMap<String,Snapshot>();
		// SHOW CREATE has no bulk equivalent for full native options or session temporary shadows.
		try (var context = CanonicalDdl.open(connection)) {
			for (final var entry : actual.entrySet()) {
				final String id = ids.get(entry.getKey());
				if (id == null) throw new IllegalArgumentException("Cannot establish InnoDB object identity for "+name(entry.getValue()));
				try (var statement = connection.createStatement()) {
					statement.setQueryTimeout(5);
					try (var rows = statement.executeQuery("SHOW CREATE TABLE "+name(entry.getValue()))) {
						if (!rows.next()) throw new SQLException("Missing table definition");
						result.put(identity(requested.get(entry.getKey())),new Snapshot(id,fingerprint(rows.getString(2),entry.getValue().getName())));
					}
				}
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
		name(target); name(stage); final var session=new MySqlTablePublicationProvider().session(connection);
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
		String saved;
		try (var statement=connection.createStatement(); var rows=statement.executeQuery("SELECT @@SESSION.lock_wait_timeout")) {
			if (!rows.next()) throw new SQLException("Cannot read metadata lock timeout");
			saved=rows.getString(1);
		}
		Throwable failure=null;
		try (var statement=connection.createStatement()) {
			statement.execute("SET SESSION lock_wait_timeout=5");
			statement.execute(sql);
		} catch (SQLException | RuntimeException | Error e) { failure=e; throw e; }
		finally {
			try (var statement=connection.prepareStatement("SET SESSION lock_wait_timeout=?")) {
				statement.setLong(1,Long.parseLong(saved)); statement.execute();
			} catch (SQLException restore) { if (failure!=null) failure.addSuppressed(restore); else throw restore; }
		}
	}

	/** Canonical SHOW CREATE output without leaving mode, quoting or timezone changes behind. */
	private record CanonicalDdl(Connection connection, Map<String,String> saved) implements AutoCloseable {
		static CanonicalDdl open(Connection connection) throws SQLException {
			final var saved=new LinkedHashMap<String,String>();
			try (var statement=connection.createStatement(); var rows=statement.executeQuery(
					"SELECT @@SESSION.sql_mode, @@SESSION.sql_quote_show_create, @@SESSION.time_zone")) {
				if (!rows.next()) throw new SQLException("Cannot read SHOW CREATE context");
				saved.put("sql_mode",rows.getString(1)); saved.put("sql_quote_show_create",rows.getString(2)); saved.put("time_zone",rows.getString(3));
			}
			final var context=new CanonicalDdl(connection,saved);
			try (var statement=connection.createStatement()) {
				statement.execute("SET SESSION sql_mode='', sql_quote_show_create=1, time_zone='+00:00'");
			} catch (SQLException | RuntimeException | Error failure) {
				try { context.close(); } catch (SQLException restore) { failure.addSuppressed(restore); }
				throw failure;
			}
			return context;
		}
		@Override public void close() throws SQLException {
			SQLException failure=null;
			for (var entry : saved.entrySet()) {
				try (var statement=connection.prepareStatement("SET SESSION "+entry.getKey()+"=?")) {
					if (entry.getKey().equals("sql_quote_show_create")) statement.setInt(1,Integer.parseInt(entry.getValue()));
					else statement.setString(1,entry.getValue());
					statement.execute();
				} catch (SQLException restore) { if (failure==null) failure=restore; else failure.addSuppressed(restore); }
			}
			if (failure!=null) throw failure;
		}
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
