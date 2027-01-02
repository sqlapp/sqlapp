/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.util.Objects;

/**
 * Options of {@link DbTest#load(LoadOptions, String...)}.
 *
 * @param strategy     what happens before the insert
 * @param syncCounters whether identity counters are raised after the insert
 */
public record LoadOptions(LoadStrategy strategy, SyncCounters syncCounters) {

	private static final LoadOptions DEFAULTS = new LoadOptions(LoadStrategy.CLEAN_INSERT, SyncCounters.AUTO);

	public LoadOptions {
		Objects.requireNonNull(strategy, "strategy");
		Objects.requireNonNull(syncCounters, "syncCounters");
	}

	/** {@link LoadStrategy#CLEAN_INSERT} with {@link SyncCounters#AUTO}. */
	public static LoadOptions defaults() {
		return DEFAULTS;
	}

	public LoadOptions withStrategy(final LoadStrategy strategy) {
		return new LoadOptions(strategy, syncCounters);
	}

	public LoadOptions withSyncCounters(final SyncCounters syncCounters) {
		return new LoadOptions(strategy, syncCounters);
	}
}
