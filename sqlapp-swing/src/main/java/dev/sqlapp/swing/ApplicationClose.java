/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.Desktop;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Decides whether the application may close: running work blocks it, unsaved
 * editors may veto it. Closing the window and quitting from the macOS
 * application menu use the same decision.
 */
final class ApplicationClose {
	private final BooleanSupplier activity;
	private final Runnable activityNotice;
	private final List<BooleanSupplier> discardChecks;
	private boolean deciding;

	/**
	 * @param activity       whether an operation is running
	 * @param activityNotice tells the user that an operation is running
	 * @param discardChecks  each asks about unsaved changes when there are any and
	 *                       returns whether they may be lost
	 */
	ApplicationClose(final BooleanSupplier activity, final Runnable activityNotice,
			final List<BooleanSupplier> discardChecks) {
		this.activity = activity;
		this.activityNotice = activityNotice;
		this.discardChecks = List.copyOf(discardChecks);
	}

	/**
	 * Asks where necessary. A second request while a question is open is refused,
	 * because quitting from the application menu is possible during a dialog.
	 *
	 * @return whether the application may close now
	 */
	boolean request() {
		if (deciding)
			return false;
		deciding = true;
		try {
			if (activity.getAsBoolean()) {
				activityNotice.run();
				return false;
			}
			for (final BooleanSupplier check : discardChecks) {
				if (!check.getAsBoolean())
					return false;
			}
			// An operation may have started while a question was open.
			return !activity.getAsBoolean();
		} finally {
			deciding = false;
		}
	}

	/**
	 * Handles Quit of the application menu (Cmd+Q on macOS), which otherwise ends
	 * the application without a window event. Other systems have no such handler.
	 */
	void installQuitHandler() {
		if (!Desktop.isDesktopSupported())
			return;
		final var desktop = Desktop.getDesktop();
		if (!desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER))
			return;
		desktop.setQuitHandler((event, response) -> {
			if (request())
				response.performQuit();
			else
				response.cancelQuit();
		});
	}
}
