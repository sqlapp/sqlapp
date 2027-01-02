/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;

/**
 * Changes the project of the application. It is refused while an operation
 * runs, and asks about a design that is not saved, because the designer shows
 * the project. The SQL and job editors keep their text.
 */
final class ProjectWorkspace {
	private interface Action {
		void run() throws IOException;
	}

	private final ProjectSession session;
	private final BooleanSupplier activity;
	private final BooleanSupplier canDiscard;
	private final Consumer<SqlappProject> designer;
	private final Consumer<String> notice;

	/**
	 * @param activity   whether an operation is running
	 * @param canDiscard asks about unsaved changes of the designer
	 * @param designer   receives the new project, or null
	 * @param notice     tells the user why the project was not changed
	 */
	ProjectWorkspace(final ProjectSession session, final BooleanSupplier activity, final BooleanSupplier canDiscard,
			final Consumer<SqlappProject> designer, final Consumer<String> notice) {
		this.session = session;
		this.activity = activity;
		this.canDiscard = canDiscard;
		this.designer = designer;
		this.notice = notice;
	}

	/** @return whether the project is open now */
	boolean open(final Path folder) {
		// The same project again keeps what was entered on the screens.
		return change(() -> {
			if (session.project() == null || !session.project().folder().equals(folder.toAbsolutePath().normalize()))
				session.open(folder);
		});
	}

	boolean setPaths(final Map<Item, Path> paths) {
		return change(() -> session.setPaths(paths));
	}

	/** @return false while an operation runs */
	boolean setLevel(final String level) {
		if (isBusy())
			return false;
		session.setLevel(level);
		return true;
	}

	/** @return false while an operation runs */
	boolean setConnection(final String name) {
		if (isBusy())
			return false;
		session.setConnection(name);
		return true;
	}

	private boolean isBusy() {
		if (!activity.getAsBoolean())
			return false;
		notice.accept("An operation is running. Wait for its result before changing the project.");
		return true;
	}

	boolean close() {
		return change(session::close);
	}

	private boolean change(final Action action) {
		if (isBusy() || !canDiscard.getAsBoolean())
			return false;
		try {
			action.run();
		} catch (final IOException | RuntimeException e) {
			notice.accept("The project cannot be opened: " + EditorStatusPanel.failureMessage(e));
			return false;
		}
		designer.accept(session.project());
		return true;
	}
}
