/*
 * Copyright (C) 2007-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

class AbstractCommandContextTest {

	private static class RecordingCommand extends AbstractCommand {
		private Map<String, Object> seen;

		@Override
		protected void doRun() {
			this.seen = Map.copyOf(getContext().entrySet().stream()
					.collect(java.util.LinkedHashMap::new,
							(m, e) -> m.put(e.getKey(), e.getValue() == null ? "<NULL>" : e.getValue()),
							Map::putAll));
		}
	}

	@Test
	void unprefixedEnvironmentVariablesAndSystemPropertiesAreNotPopulated() {
		String propKey = "sqlapp.test.context.not.populated";
		String previous = System.getProperty(propKey);
		System.setProperty(propKey, "from-sysprop");
		try {
			String envKey = System.getenv().keySet().stream()
					.filter(k -> !k.startsWith(AbstractCommand.CONTEXT_ENV_PREFIX))
					.findFirst()
					.orElse(null);

			RecordingCommand command = new RecordingCommand();
			command.run();

			assertFalse(command.getContext().containsKey(propKey));
			assertFalse(command.seen.containsKey(propKey));
			if (envKey != null) {
				assertFalse(command.getContext().containsKey(envKey));
				assertFalse(command.seen.containsKey(envKey));
			}
		} finally {
			if (previous == null) {
				System.clearProperty(propKey);
			} else {
				System.setProperty(propKey, previous);
			}
		}
	}

	@Test
	void prefixedSystemPropertyPopulatesContextAndRespectsExplicitCallerValues() {
		String suffixKey = "schemaNameSuffix";
		String nullKey = "nullableParam";
		String fullSuffixProp = AbstractCommand.CONTEXT_PROPERTY_PREFIX + suffixKey;
		String fullNullProp = AbstractCommand.CONTEXT_PROPERTY_PREFIX + nullKey;
		String previousSuffix = System.getProperty(fullSuffixProp);
		String previousNull = System.getProperty(fullNullProp);
		System.setProperty(fullSuffixProp, "_from_sysprop");
		System.setProperty(fullNullProp, "should-not-overwrite");
		try {
			RecordingCommand defaultCommand = new RecordingCommand();
			defaultCommand.run();
			assertEquals("_from_sysprop", defaultCommand.getContext().get(suffixKey));
			assertEquals("_from_sysprop", defaultCommand.seen.get(suffixKey));

			RecordingCommand explicitCommand = new RecordingCommand();
			explicitCommand.getContext().put(suffixKey, "_from_caller");
			explicitCommand.getContext().put(nullKey, null);
			explicitCommand.run();
			assertEquals("_from_caller", explicitCommand.getContext().get(suffixKey));
			assertTrue(explicitCommand.getContext().containsKey(nullKey));
			assertNull(explicitCommand.getContext().get(nullKey));
			assertEquals("<NULL>", explicitCommand.seen.get(nullKey));
		} finally {
			if (previousSuffix == null) {
				System.clearProperty(fullSuffixProp);
			} else {
				System.setProperty(fullSuffixProp, previousSuffix);
			}
			if (previousNull == null) {
				System.clearProperty(fullNullProp);
			} else {
				System.setProperty(fullNullProp, previousNull);
			}
		}
	}

	@Test
	void prefixedEnvironmentAndSystemPropertiesFollowPrecedenceAndIgnoreUnprefixed() {
		Map<String, String> env = Map.of(
				"AWS_SECRET_ACCESS_KEY", "do-not-expose",
				"SQLAPP_PARAM_", "empty-name-ignored",
				"SQLAPP_PARAM_envOnly", "from-env",
				"SQLAPP_PARAM_both", "from-env",
				"SQLAPP_PARAM_callerWins", "from-env");
		Properties props = new Properties();
		props.setProperty("unrelated.prop", "do-not-expose");
		props.setProperty("sqlapp.param.", "empty-name-ignored");
		props.setProperty("sqlapp.param.propOnly", "from-prop");
		props.setProperty("sqlapp.param.both", "from-prop");
		props.setProperty("sqlapp.param.callerWins", "from-prop");

		RecordingCommand command = new RecordingCommand() {
			@Override
			protected void initializeContext() {
				initializeContext(env, props);
			}
		};
		command.getContext().put("callerWins", "from-caller");
		command.run();

		assertFalse(command.getContext().containsKey("AWS_SECRET_ACCESS_KEY"));
		assertFalse(command.getContext().containsKey("unrelated.prop"));
		assertFalse(command.getContext().containsKey(""));
		assertEquals("from-env", command.getContext().get("envOnly"));
		assertEquals("from-prop", command.getContext().get("propOnly"));
		assertEquals("from-prop", command.getContext().get("both"));
		assertEquals("from-caller", command.getContext().get("callerWins"));
	}
}
