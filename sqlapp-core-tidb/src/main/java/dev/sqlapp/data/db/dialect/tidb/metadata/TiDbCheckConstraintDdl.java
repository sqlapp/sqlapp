/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.util.regex.Pattern;
import dev.sqlapp.data.schemas.CheckConstraint;

/** Resolves the enforcement suffix of the exact server-reported CHECK expression. */
final class TiDbCheckConstraintDdl {
	private TiDbCheckConstraintDdl() { }

	/** Null means this table does not contain the catalog constraint. */
	static Boolean enforced(String ddl, CheckConstraint constraint) {
		String definition = "CONSTRAINT " + quote(constraint.getName()) + " CHECK (" + constraint.getExpression() + ")";
		var match = Pattern.compile("(?m)^\\h*" + Pattern.quote(definition)).matcher(ddl);
		if (!match.find()) return null;
		String suffix = ddl.substring(match.end()).stripLeading();
		if (suffix.startsWith("/*!")) {
			int end = suffix.indexOf("*/");
			if (end < 0) throw new IllegalStateException("Unterminated TiDB CHECK enforcement comment");
			String option = suffix.substring(3, end).replaceFirst("^\\d+\\s*", "").trim();
			if (option.equalsIgnoreCase("NOT ENFORCED")) return false;
			if (option.equalsIgnoreCase("ENFORCED")) return true;
			throw new IllegalStateException("Unknown TiDB CHECK enforcement suffix: " + option);
		}
		if (suffix.matches("(?is)^NOT\\s+ENFORCED\\b.*")) return false;
		if (suffix.matches("(?is)^ENFORCED\\b.*") || suffix.isEmpty() || suffix.startsWith(",") || suffix.startsWith(")"))
			return true;
		throw new IllegalStateException("Cannot read TiDB CHECK enforcement: " + constraint.getName());
	}

	static String quote(String name) { return "`" + name.replace("`", "``") + "`"; }
}
