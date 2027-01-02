/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.util.JsonConverter;

/** Complete user-level selection: a fixed list, NONE, ALL or ALL EXCEPT. */
public record ClickHouseDefaultRoles(boolean allGranted, List<String> roles) {
	public static final String SPECIFICS_KEY = "clickhouse.default_roles";

	public ClickHouseDefaultRoles {
		roles = List.copyOf(Objects.requireNonNull(roles, "roles"));
		var names = new HashSet<String>();
		for (String role : roles)
			if (role.isBlank() || !role.equals(role.trim()) || !names.add(role))
				throw new IllegalArgumentException("ClickHouse default-role names must be nonblank, distinct and preserve Schema identity");
	}

	public static ClickHouseDefaultRoles none() { return new ClickHouseDefaultRoles(false, List.of()); }
	public static ClickHouseDefaultRoles all() { return new ClickHouseDefaultRoles(true, List.of()); }
	public static ClickHouseDefaultRoles only(String... roles) { return new ClickHouseDefaultRoles(false, List.of(roles)); }
	public static ClickHouseDefaultRoles allExcept(String... roles) { return new ClickHouseDefaultRoles(true, List.of(roles)); }

	public User setOn(User user) {
		user.getSpecifics().put(SPECIFICS_KEY, new JsonConverter().toJsonString(this));
		return user;
	}

	public static Optional<ClickHouseDefaultRoles> get(User user) {
		String json = user.getSpecifics().get(SPECIFICS_KEY);
		if (json == null)
			return Optional.empty();
		var selection = (ClickHouseDefaultRoles) new JsonConverter().getObjectMapper().readerFor(ClickHouseDefaultRoles.class)
				.with(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
				.with(tools.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
				.with(tools.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).readValue(json);
		if (selection == null)
			throw new IllegalArgumentException("Null ClickHouse default-role selection");
		return Optional.of(selection);
	}
}
