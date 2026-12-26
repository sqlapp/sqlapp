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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class AbstractCommandContextTest {

	private static final class RecordingCommand extends AbstractCommand {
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
	void explicitContextValuesWinOverSystemPropertiesAndEnvironment() {
		String propKey = "sqlapp.test.context.precedence";
		String previous = System.getProperty(propKey);
		System.setProperty(propKey, "from-sysprop");
		try {
			String envKey = System.getenv().keySet().stream().findFirst().orElse(null);

			RecordingCommand command = new RecordingCommand();
			command.getContext().put(propKey, "from-caller");
			if (envKey != null) {
				command.getContext().put(envKey, "caller-env-override");
			}
			command.run();

			assertEquals("from-caller", command.getContext().get(propKey));
			if (envKey != null) {
				assertEquals("caller-env-override", command.getContext().get(envKey));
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
	void explicitNullContextValueIsNotOverwritten() {
		String propKey = "sqlapp.test.context.explicit.null";
		String previous = System.getProperty(propKey);
		System.setProperty(propKey, "from-sysprop");
		try {
			RecordingCommand command = new RecordingCommand();
			command.getContext().put(propKey, null);
			command.run();

			assertTrue(command.getContext().containsKey(propKey));
			assertNull(command.getContext().get(propKey));
		} finally {
			if (previous == null) {
				System.clearProperty(propKey);
			} else {
				System.setProperty(propKey, previous);
			}
		}
	}

	@Test
	void systemPropertiesPopulateWhenNotSetByCaller() {
		String propKey = "sqlapp.test.context.default.sysprop";
		String previous = System.getProperty(propKey);
		System.setProperty(propKey, "from-sysprop");
		try {
			RecordingCommand command = new RecordingCommand();
			command.run();

			assertEquals("from-sysprop", command.getContext().get(propKey));
			assertEquals("from-sysprop", command.seen.get(propKey));
		} finally {
			if (previous == null) {
				System.clearProperty(propKey);
			} else {
				System.setProperty(propKey, previous);
			}
		}
	}
}
