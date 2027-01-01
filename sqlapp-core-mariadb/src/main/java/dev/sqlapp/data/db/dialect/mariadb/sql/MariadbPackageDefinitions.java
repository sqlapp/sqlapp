package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb11_40;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlStoredObjectContext;
import dev.sqlapp.data.schemas.AbstractSchemaObject;

/** Complete native DDL is authoritative; it is not split into synthetic routines. */
public final class MariadbPackageDefinitions {
	private MariadbPackageDefinitions() { }
	public static String complete(AbstractSchemaObject<?> object, boolean body, Dialect dialect) {
		List<String> definition = object.getDefinition();
		String text = definition == null ? "" : String.join("\n", definition).strip();
		String kind = body ? "PACKAGE\\s+BODY" : "PACKAGE(?!\\s+BODY)";
		if (!text.matches("(?is)CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:DEFINER\\s*=.+?\\s+)?" + kind + "\\s+.+"))
			throw new IllegalArgumentException("MariaDB requires complete CREATE " + (body ? "PACKAGE BODY" : "PACKAGE") + " in definition: " + object.getName());
		String mode = object.getSpecifics().get(MySqlStoredObjectContext.SQL_MODE);
		if(mode==null && "true".equals(object.getSpecifics().get("mariadb_sql_mode_empty"))) mode="";
		if (!(dialect instanceof Mariadb11_40) && mode != null && !java.util.Arrays.asList(mode.split(",")).contains("ORACLE"))
			throw new IllegalArgumentException("MariaDB packages before 11.4 require their Oracle creation mode");
		return text;
	}
	public static String replacing(String text) {
		return text.matches("(?is)CREATE\\s+OR\\s+REPLACE\\s+.*") ? text : text.replaceFirst("(?i)^CREATE\\s+", "CREATE OR REPLACE ");
	}
}
