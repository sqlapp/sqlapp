/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.util;

/** Specifics of a {@link dev.sqlapp.data.schemas.User} on Firebird 3.0 and later. */
public final class FirebirdUsers {
	/** The authentication plugins that know the user, separated by commas. */
	public static final String PLUGINS = "firebird.plugins";
	/** {@code false} for a user that cannot log in. */
	public static final String ACTIVE = "firebird.active";
	public static final String FIRST_NAME = "firebird.first_name";
	public static final String MIDDLE_NAME = "firebird.middle_name";
	public static final String LAST_NAME = "firebird.last_name";

	private FirebirdUsers() {
	}
}
