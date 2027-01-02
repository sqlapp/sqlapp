/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.util.JsonConverter;

/** Complete allowed-host selection. Empty lists mean HOST NONE. */
public record ClickHouseUserHosts(List<String> ip, List<String> names, List<String> regexps) {
	public static final String SPECIFICS_KEY = "clickhouse.user_hosts";

	public ClickHouseUserHosts {
		ip = copy(ip);
		names = copy(names);
		regexps = copy(regexps);
	}

	private static List<String> copy(List<String> values) {
		var result = List.copyOf(Objects.requireNonNull(values, "host values"));
		if (result.stream().anyMatch(String::isEmpty))
			throw new IllegalArgumentException("ClickHouse host values must not be empty");
		return result;
	}

	public User setOn(User user) {
		user.getSpecifics().put(SPECIFICS_KEY, new JsonConverter().toJsonString(this));
		return user;
	}

	public static Optional<ClickHouseUserHosts> get(User user) {
		String json = user.getSpecifics().get(SPECIFICS_KEY);
		if (json == null)
			return Optional.empty();
		var hosts = (ClickHouseUserHosts) new JsonConverter().getObjectMapper().readerFor(ClickHouseUserHosts.class)
				.with(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
				.with(tools.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES).readValue(json);
		if (hosts == null)
			throw new IllegalArgumentException("Null ClickHouse allowed-host selection");
		return Optional.of(hosts);
	}
}
