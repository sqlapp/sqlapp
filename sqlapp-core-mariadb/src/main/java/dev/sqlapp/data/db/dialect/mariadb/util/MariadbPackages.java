/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.util;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_35;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbPackageDefinitions;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlStoredObjectContext;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;

/** Context-aware native package lifecycle. DDL commits independently; a partial failure is not rolled back. */
public final class MariadbPackages {
	private MariadbPackages() { }

	/** Creates the specification followed by its attached Schema package body, if present. */
	public static List<SqlOperation> create(Connection connection, Package specification) throws SQLException {
		return apply(connection,specification,false);
	}

	/** Replaces the specification and restores its attached target body, preserving native grants. */
	public static List<SqlOperation> replace(Connection connection, Package specification) throws SQLException {
		return apply(connection,specification,true);
	}

	/** Creates or replaces only the implementation, leaving the specification unchanged. */
	public static List<SqlOperation> replaceBody(Connection connection, PackageBody body) throws SQLException {
		return applyObjects(connection,List.of(body),true,SqlType.CREATE);
	}

	/** Drops a specification and its native body/grants. */
	public static List<SqlOperation> drop(Connection connection, Package specification) throws SQLException {
		return applyObjects(connection,List.of(specification),false,SqlType.DROP);
	}

	/** Drops only the native body, leaving the specification present. */
	public static List<SqlOperation> dropBody(Connection connection, PackageBody body) throws SQLException {
		return applyObjects(connection,List.of(body),false,SqlType.DROP);
	}

	/** Replays a package grant through the existing privilege generator under a parse-compatible mode. */
	public static List<SqlOperation> grant(Connection connection,dev.sqlapp.data.schemas.RoutinePrivilege privilege) throws SQLException {
		return privilege(connection,privilege,SqlType.GRANT);
	}
	public static List<SqlOperation> revoke(Connection connection,dev.sqlapp.data.schemas.RoutinePrivilege privilege) throws SQLException {
		return privilege(connection,privilege,SqlType.REVOKE);
	}
	private static List<SqlOperation> privilege(Connection connection,dev.sqlapp.data.schemas.RoutinePrivilege privilege,SqlType type) throws SQLException {
		var dialect=DialectResolver.getInstance().getDialect(connection);
		if(!(dialect instanceof Mariadb10_35)) throw new IllegalArgumentException("MariaDB package grants require 10.3.5 or later");
		String kind=privilege.getSpecifics().get("ROUTINE_KIND");
		if(!"PACKAGE".equalsIgnoreCase(kind) && !"PACKAGE BODY".equalsIgnoreCase(kind)) throw new IllegalArgumentException("Expected a package privilege");
		if(!connection.getAutoCommit()) throw new IllegalArgumentException("Package grants require a dedicated auto-commit connection");
		try(Statement st=connection.createStatement();ResultSet rs=st.executeQuery("SELECT @@in_transaction")) {
			if(!rs.next() || rs.getBoolean(1)) throw new IllegalArgumentException("Package grants must not commit an existing transaction");
		}
		var context=new Package(privilege.getObjectName()).setSchemaName(privilege.getSchemaName());
		if(!(dialect instanceof dev.sqlapp.data.db.dialect.mariadb.Mariadb11_40)) context.getSpecifics().put(MySqlStoredObjectContext.SQL_MODE,"ORACLE");
		return MySqlStoredObjectContext.execute(connection,context,dialect.createSqlFactoryRegistry().createSqlRequired(privilege,type));
	}

	private static List<SqlOperation> apply(Connection connection, Package specification, boolean replace) throws SQLException {
		List<AbstractSchemaObject<?>> objects=new ArrayList<>();objects.add(specification);
		PackageBody body=specification.getBody();
		if (body!=null) objects.add(body);
		if (replace && body==null) {
			try (PreparedStatement ps=connection.prepareStatement("SELECT 1 FROM mysql.proc WHERE db=? AND name=? AND type='PACKAGE BODY'")) {
				ps.setString(1,specification.getSchemaName());ps.setString(2,specification.getName());
				try(ResultSet rs=ps.executeQuery()) {if(rs.next()) throw new IllegalArgumentException("Replacing this specification drops its existing body; attach the target body in its Schema");}
			}
		}
		return applyObjects(connection,objects,replace,SqlType.CREATE);
	}

	private static List<SqlOperation> applyObjects(Connection connection,List<AbstractSchemaObject<?>> objects,boolean replace,SqlType type) throws SQLException {
		var dialect=DialectResolver.getInstance().getDialect(connection);
		if(!(dialect instanceof Mariadb10_35)) throw new IllegalArgumentException("MariaDB packages require 10.3.5 or later");
		if(!connection.getAutoCommit()) throw new IllegalArgumentException("Package DDL requires a dedicated auto-commit connection");
		try(Statement st=connection.createStatement();ResultSet rs=st.executeQuery("SELECT @@in_transaction")) {
			if(!rs.next() || rs.getBoolean(1)) throw new IllegalArgumentException("Package DDL must not commit an existing transaction");
		}
		List<AbstractSchemaObject<?>> prepared=new ArrayList<>();
		for(var original:objects) {
			AbstractSchemaObject<?> copy=original instanceof Package value ? value.clone() : ((PackageBody)original).clone();
			copy.setSchemaName(original.getSchemaName());
			if("true".equals(copy.getSpecifics().get("mariadb_sql_mode_empty"))) copy.getSpecifics().putIfAbsent(MySqlStoredObjectContext.SQL_MODE,"");
			if(copy.getSchemaName()==null || copy.getSchemaName().isBlank()) throw new IllegalArgumentException("Package creation requires its Schema identity");
			if(type==SqlType.CREATE) {
				String ddl=MariadbPackageDefinitions.complete(copy,copy instanceof PackageBody,dialect);
				if(replace) copy.setDefinition(MariadbPackageDefinitions.replacing(ddl));
			} else if (!(dialect instanceof dev.sqlapp.data.db.dialect.mariadb.Mariadb11_40)) {
				copy.getSpecifics().put(MySqlStoredObjectContext.SQL_MODE,"ORACLE");
			}
			// Preflight every component before replacing the specification can discard the body.
			dialect.createSqlFactoryRegistry().createSqlRequired(copy,type);
			String expected=copy.getSpecifics().get("mariadb_db_collation");
			if(type==SqlType.CREATE && expected!=null) {
				try(PreparedStatement ps=connection.prepareStatement("SELECT DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?")) {
					ps.setString(1,copy.getSchemaName());
					try(ResultSet rs=ps.executeQuery()) {if(!rs.next() || !expected.equalsIgnoreCase(rs.getString(1))) throw new IllegalArgumentException("Target schema collation differs from package creation context: "+copy.getSchemaName());}
				}
			}
			prepared.add(copy);
		}
		List<SqlOperation> completed=new ArrayList<>();
		try {
			for(var object:prepared) completed.addAll(createInContext(connection,object,type));
			return List.copyOf(completed);
		} catch(SQLException failure) {
			throw new SQLException("MariaDB package DDL is nontransactional; "+completed.size()+" operations returned successfully; the failing DDL or context restore may already have committed. Inspect specification/body before retry: "+failure.getMessage(),failure.getSQLState(),failure.getErrorCode(),failure);
		}
	}

	private static List<SqlOperation> createInContext(Connection connection,AbstractSchemaObject<?> object,SqlType type) throws SQLException {
		var operations=DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry().createSqlRequired(object,type);
		String collation=object.getSpecifics().get(MySqlStoredObjectContext.COLLATION_CONNECTION);
		if(collation==null) return MySqlStoredObjectContext.execute(connection,object,operations);
		String saved;
		try(Statement st=connection.createStatement();ResultSet rs=st.executeQuery("SELECT @@collation_connection")) {
			if(!rs.next()) throw new SQLException("Cannot read package creation collation");saved=rs.getString(1);
		}
		Throwable failure=null;
		try {
			setCollation(connection,collation);
			return MySqlStoredObjectContext.execute(connection,object,operations);
		} catch(SQLException|RuntimeException|Error error) {failure=error;throw error;}
		finally {
			try {setCollation(connection,saved);} catch(SQLException restore) {if(failure==null) throw restore;failure.addSuppressed(restore);}
		}
	}
	private static void setCollation(Connection connection,String value) throws SQLException {
		try(PreparedStatement ps=connection.prepareStatement("SET SESSION collation_connection=?")) {ps.setString(1,value);ps.execute();}
	}
}
