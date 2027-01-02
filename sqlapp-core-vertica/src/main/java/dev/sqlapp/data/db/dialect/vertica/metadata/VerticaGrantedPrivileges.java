/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import java.util.ArrayList;
import java.util.List;

/** One entry of {@code GRANTS.privileges_description}, where a star means WITH GRANT OPTION. */
record VerticaGrantedPrivileges(String privilege, boolean grantable) {

	static List<VerticaGrantedPrivileges> parse(final String descriptions) {
		final List<VerticaGrantedPrivileges> result = new ArrayList<>();
		if (descriptions == null) {
			return result;
		}
		for (String description : descriptions.split(",")) {
			final String privilege = description.trim();
			if (privilege.endsWith("*")) {
				result.add(new VerticaGrantedPrivileges(privilege.substring(0, privilege.length() - 1).trim(), true));
			} else if (!privilege.isEmpty()) {
				result.add(new VerticaGrantedPrivileges(privilege, false));
			}
		}
		return result;
	}
}
