/**
 * Copyright (C) 2007-2025 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-gradle-plugin.
 *
 * sqlapp-gradle-plugin is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-gradle-plugin is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-gradle-plugin.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.gradle.plugins;

import java.io.File;
import java.io.PrintStream;
import java.util.Set;

import org.gradle.api.DefaultTask;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.logging.Logger;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.AbstractCommand;
import dev.sqlapp.data.db.command.ConsoleOutputLevel;
import dev.sqlapp.gradle.plugins.properties.ConsoleOutputLevelTaskProperty;
import dev.sqlapp.gradle.plugins.properties.ContextTaskProperty;
import dev.sqlapp.gradle.plugins.properties.DebugTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TaskPropertiesEnum;
import dev.sqlapp.gradle.plugins.util.ClassLoaderCacheService;
import dev.sqlapp.gradle.plugins.util.CreatedDataSources;
import dev.sqlapp.gradle.plugins.util.GradleLoggerPrintStream;
import dev.sqlapp.gradle.plugins.util.JarNameUtils;

@DisableCachingByDefault
public abstract class AbstractTask<T extends AbstractCommand> extends DefaultTask
		implements DebugTaskProperty, ContextTaskProperty, ConsoleOutputLevelTaskProperty {

	@Classpath
	public abstract ConfigurableFileCollection getRuntimeClasspath();

	/**
	 * Build-scoped cache of the class loaders used to run commands. The class
	 * loaders are closed when the build finishes.
	 */
	@Internal
	public abstract Property<ClassLoaderCacheService> getClassLoaderCache();

	public AbstractTask() {
		TaskPropertiesEnum.initializeAll(getProject().getObjects(), this);
		final Provider<ClassLoaderCacheService> classLoaderCache = ClassLoaderCacheService
				.register(getProject().getGradle());
		getClassLoaderCache().convention(classLoaderCache);
		usesService(classLoaderCache);
		// Configuration Phase で取得
		final Configuration conf = getProject().getConfigurations().findByName("runtimeClasspath");
		if (conf != null && conf.isCanBeResolved()) {
			getRuntimeClasspath().from(conf);
		}
	}

	/**
	 * Created on first use rather than in the constructor. Not part of the task
	 * state, so it is never serialized into the configuration cache.
	 */
	private transient T command;

	@TaskAction
	public void exec() {
		run(internalCommand());
	}

	protected abstract T createCommand();

	protected void run(T command) {
		// A disabled task never reaches its action; Gradle reports it as SKIPPED.
		final ClassLoader createCls = getClassLoaderCache().get().getClassLoader(getRuntimeClasspath().getFiles());
		final ClassLoader cls = Thread.currentThread().getContextClassLoader();
		final PrintStream originalOut = command.getOut();
		final PrintStream originalErr = command.getErr();
		final GradleLoggerPrintStream bridgedOut = originalOut == System.out
				? new GradleLoggerPrintStream(getLogger()::lifecycle)
				: null;
		final GradleLoggerPrintStream bridgedErr = originalErr == System.err
				? new GradleLoggerPrintStream(getLogger()::error)
				: null;
		try {
			Thread.currentThread().setContextClassLoader(createCls);
			if (bridgedOut != null) {
				command.setOut(bridgedOut);
			}
			if (bridgedErr != null) {
				command.setErr(bridgedErr);
			}
			// Failures propagate to Gradle, which reports them once.
			try (CreatedDataSources.Scope dataSources = CreatedDataSources.open()) {
				initializeCommand(command);
				beforeRun(command);
				command.run();
			}
		} finally {
			if (bridgedOut != null) {
				bridgedOut.flushRemaining();
				command.setOut(originalOut);
			}
			if (bridgedErr != null) {
				bridgedErr.flushRemaining();
				command.setErr(originalErr);
			}
			Thread.currentThread().setContextClassLoader(cls);
		}
	}

	protected void initializeCommand(T command) {
		// Extensionがない場合は自分自身のを使用する
		TaskPropertiesEnum.setDebugProperties(this, command);
		TaskPropertiesEnum.setAllProperties(this, command);
		if (!getConsoleOutputLevel().isPresent()) {
			final ConsoleOutputLevel level = resolveDefaultConsoleOutputLevel(getLogger());
			if (level != null) {
				command.setConsoleOutputLevel(level);
			}
		}
	}

	static ConsoleOutputLevel resolveDefaultConsoleOutputLevel(final Logger gradleLogger) {
		if (gradleLogger.isDebugEnabled()) {
			return ConsoleOutputLevel.DEBUG;
		}
		if (!gradleLogger.isLifecycleEnabled() && !gradleLogger.isWarnEnabled()) {
			return ConsoleOutputLevel.ERROR;
		}
		return null;
	}

	protected void beforeRun(T command) {

	}

	public T internalCommand() {
		if (command == null) {
			command = createCommand();
		}
		return command;
	}

	protected static ClassLoader createClassLoader(Set<File> resolvedFiles) {
		return ClassLoaderCacheService.createClassLoader(resolvedFiles);
	}

	protected static boolean isDeleteTarget(File f) {
		return JarNameUtils.isTarget(f);
	}
}
