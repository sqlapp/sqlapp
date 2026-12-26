package dev.sqlapp.data.db.maintenance.index;

import java.util.List;
import java.util.Objects;

/**
 * The decision for one index partition, with its evidence.
 *
 * @param measurement the measured index partition
 * @param action      what to do
 * @param online      a rebuild runs with {@code ONLINE = ON}
 * @param resumable   a rebuild runs with {@code RESUMABLE = ON}
 * @param fallback    what an offline rebuild becomes when the apply does not
 *                    allow {@code INDEX_REBUILD_OFFLINE}: {@code REORGANIZE},
 *                    {@code SKIPPED}, or {@code null} for an online rebuild and
 *                    every other action
 * @param rule        the rule that matched, such as
 *                    {@code fragmentation 42.0 >= rebuildFrom 30.0}
 * @param reasons     why the decision differs from the rule: fallbacks,
 *                    exclusions and restrictions
 */
public record IndexPlanItem(IndexMeasurement measurement, Action action, boolean online, boolean resumable,
		Action fallback, String rule, List<String> reasons) {

	public IndexPlanItem {
		Objects.requireNonNull(measurement, "measurement");
		Objects.requireNonNull(action, "action");
		reasons = reasons == null ? List.of() : List.copyOf(reasons);
	}

	/** @return whether the item is a rebuild that runs offline */
	public boolean offlineRebuild() {
		return action == Action.REBUILD && !online;
	}

	/** @return whether the item changes the index */
	public boolean changes() {
		return action == Action.REORGANIZE || action == Action.REBUILD;
	}

	/** Decision for an index partition. */
	public enum Action {
		/** Below the thresholds, or fewer pages than {@code minPageCount}. */
		NONE(0),
		/** {@code ALTER INDEX ... REORGANIZE}. */
		REORGANIZE(1),
		/** {@code ALTER INDEX ... REBUILD}. */
		REBUILD(2),
		/** Never maintained: disabled, hypothetical, heap, columnstore and others. */
		EXCLUDED(0),
		/** Needed but not possible with the policy; see the reasons. */
		SKIPPED(0),
		/** Needed but not possible on this database or for this index. */
		UNSUPPORTED(0),
		/** The measurement or the policy is invalid. */
		INVALID(0);

		private final int weight;

		Action(int weight) {
			this.weight = weight;
		}

		/**
		 * @return how heavy the operation is: {@code REBUILD} is heavier than
		 *         {@code REORGANIZE}, which is heavier than no operation
		 */
		public int weight() {
			return weight;
		}
	}
}
