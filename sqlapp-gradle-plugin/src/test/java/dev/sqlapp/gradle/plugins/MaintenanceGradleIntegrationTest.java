package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.gradle.api.logging.Logger;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.ConsoleOutputLevel;
import dev.sqlapp.gradle.plugins.util.GradleLoggerPrintStream;

class MaintenanceGradleIntegrationTest {

	@TempDir
	Path projectDir;

	@Test
	void bridgesLinesToGradleLoggerAcrossLineEndings() {
		final List<String> lines = new ArrayList<>();
		try (GradleLoggerPrintStream stream = new GradleLoggerPrintStream(lines::add)) {
			stream.print("first\nsecond\r\nthird");
			stream.flushRemaining();
			stream.println("fourth");
			stream.print("fifth");
		}
		assertEquals(List.of("first", "second", "third", "fourth", "fifth"), lines);
	}

	@Test
	void resolvesDefaultConsoleOutputLevelFromGradleLogger() {
		assertEquals(ConsoleOutputLevel.DEBUG,
				AbstractTask.resolveDefaultConsoleOutputLevel(logger(true, true, true)));
		assertEquals(ConsoleOutputLevel.ERROR,
				AbstractTask.resolveDefaultConsoleOutputLevel(logger(false, false, false)));
		assertNull(AbstractTask.resolveDefaultConsoleOutputLevel(logger(false, true, true)));
	}

	@Test
	void exposesMaintenanceCliOptionsInGradleHelp() throws IOException {
		Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'maintenance-cli-test'\n",
				StandardCharsets.UTF_8);
		Files.writeString(projectDir.resolve("build.gradle"), """
				plugins {
				    id 'dev.sqlapp.db'
				}
				""", StandardCharsets.UTF_8);

		final BuildResult applyHelp = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
				.withArguments("help", "--task", "applyMaintenance").build();
		assertTrue(applyHelp.getOutput().contains("--only"), applyHelp.getOutput());
		assertTrue(applyHelp.getOutput().contains("--allowed-operations"), applyHelp.getOutput());
		assertTrue(applyHelp.getOutput().contains("--output-file"), applyHelp.getOutput());
		assertTrue(applyHelp.getOutput().contains("--approved-plan-file"), applyHelp.getOutput());
		assertTrue(applyHelp.getOutput().contains("--max-duration"), applyHelp.getOutput());

		final BuildResult planHelp = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
				.withArguments("help", "--task", "planMaintenance").build();
		assertTrue(planHelp.getOutput().contains("--only"), planHelp.getOutput());
		assertTrue(planHelp.getOutput().contains("--output-file"), planHelp.getOutput());
		assertTrue(planHelp.getOutput().contains("--base-time"), planHelp.getOutput());
		assertTrue(planHelp.getOutput().contains("--count-mode"), planHelp.getOutput());
	}

	@Test
	void supportsGradleConfigurationCacheForMaintenanceTasks() throws IOException {
		Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'maintenance-cc-test'\n",
				StandardCharsets.UTF_8);
		Files.writeString(projectDir.resolve("maintenance.yaml"), """
				housekeeping:
				  runRecords:
				    keep: { days: 30 }
				    keepLatest: 0
				""", StandardCharsets.UTF_8);
		Files.writeString(projectDir.resolve("build.gradle"), """
				plugins {
				    id 'dev.sqlapp.db'
				}
				planMaintenance {
				    policyFile = file('maintenance.yaml')
				    outputFile = layout.buildDirectory.file('maintenance/plan.json')
				}
				applyMaintenance {
				    policyFile = file('maintenance.yaml')
				    outputFile = layout.buildDirectory.file('maintenance/apply-summary.json')
				}
				""", StandardCharsets.UTF_8);

		final BuildResult first = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
				.withArguments("planMaintenance", "applyMaintenance", "--configuration-cache").build();
		assertTrue(first.getOutput().contains("Configuration cache entry stored."), first.getOutput());
		assertTrue(Files.isRegularFile(projectDir.resolve("build/maintenance/plan.json")));
		assertTrue(Files.isRegularFile(projectDir.resolve("build/maintenance/apply-summary.json")));

		final BuildResult second = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
				.withArguments("planMaintenance", "applyMaintenance", "--configuration-cache").build();
		assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
	}

	private static Logger logger(final boolean debug, final boolean lifecycle, final boolean warn) {
		return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] { Logger.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "isDebugEnabled" -> debug;
				case "isLifecycleEnabled" -> lifecycle;
				case "isWarnEnabled" -> warn;
				default -> false;
				});
	}
}
