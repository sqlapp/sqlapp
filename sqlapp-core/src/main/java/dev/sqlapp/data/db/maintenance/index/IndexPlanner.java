package dev.sqlapp.data.db.maintenance.index;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.MaintenanceTables;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.OfflineFallback;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Online;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Resumable;

/**
 * Decides, without database access, what to do with each measured index
 * partition, and resolves the tables of the policies.
 * <p>
 * Thresholds are half-open: {@code fragmentation < reorganizeFrom} is nothing,
 * {@code reorganizeFrom <= fragmentation < rebuildFrom} is {@code REORGANIZE},
 * {@code fragmentation >= rebuildFrom} is {@code REBUILD}. An index partition
 * with fewer pages than {@code minPageCount} is never maintained. Every
 * exclusion, fallback and restriction is kept as a reason.
 * </p>
 */
public final class IndexPlanner {

	private IndexPlanner() {
	}

	/**
	 * The tables each policy covers.
	 *
	 * @param policies policies in file order
	 * @param tables   every user table of the database
	 * @param issues   receives the issues of each policy by ID
	 * @return the tables of each policy by ID
	 */
	public static Map<String, List<TableIdentity>> select(List<IndexPolicy> policies, List<TableIdentity> tables,
			Map<String, List<IndexPlanIssue>> issues) {
		return MaintenanceTables.select("index",
				policies.stream().map(p -> new MaintenanceTables.Target(p.id(), p.tables(), p.excludeTables())).toList(),
				tables, (id, problem) -> {
					List<IndexPlanIssue> list = issues.computeIfAbsent(id, k -> new ArrayList<>());
					if (problem != null) {
						IndexPlanIssue.Code code = IndexPlanIssue.Code.valueOf(problem.code().name());
						list.add(problem.code().isWarning() ? IndexPlanIssue.warning(code, problem.message())
								: IndexPlanIssue.error(code, problem.message()));
					}
				});
	}

	/**
	 * Plans one policy.
	 *
	 * @param policy       the policy
	 * @param environment  what the database can do
	 * @param tables       the tables the policy covers
	 * @param measurements the measurements of those tables
	 * @param issues       issues of the policy found so far
	 * @return the plan
	 */
	public static IndexPolicyResult plan(IndexPolicy policy, IndexEnvironment environment, List<TableIdentity> tables,
			List<IndexMeasurement> measurements, List<IndexPlanIssue> issues) {
		List<IndexPlanIssue> all = new ArrayList<>(issues);
		String invalid = invalidSettings(policy, environment);
		if (invalid != null) {
			all.add(IndexPlanIssue.error(IndexPlanIssue.Code.INVALID_COMBINATION, invalid));
		}
		if (policy.rebuild().resumable() == Resumable.PREFERRED && policy.rebuild().sortInTempdb()) {
			all.add(IndexPlanIssue.warning(IndexPlanIssue.Code.RESUMABLE_NOT_USED,
					"sortInTempdb: true; the policy does not use resumable rebuilds"));
		}
		List<IndexPlanItem> items = new ArrayList<>();
		for (IndexMeasurement measurement : measurements) {
			IndexPlanItem item = invalid != null
					? new IndexPlanItem(measurement, Action.INVALID, false, false, null, null, List.of(invalid))
					: decide(policy, environment, measurement);
			if (item.action() == Action.INVALID && invalid == null) {
				all.add(IndexPlanIssue.error(IndexPlanIssue.Code.DUPLICATE_MEASUREMENT,
						measurement.key() + ": " + String.join("; ", item.reasons())));
			}
			if (measurement.paused() != null) {
				all.add(IndexPlanIssue.warning(IndexPlanIssue.Code.PAUSED_REBUILD, measurement.target()
						+ " has a paused resumable rebuild (" + measurement.paused().percentComplete() + "% done)"));
			}
			items.add(item);
		}
		boolean errors = all.stream().anyMatch(i -> i.severity() == IndexPlanIssue.Severity.ERROR);
		IndexPolicyResult.Status status = errors ? IndexPolicyResult.Status.VALIDATION_FAILED
				: items.stream().anyMatch(IndexPlanItem::changes) ? IndexPolicyResult.Status.CHANGES
						: IndexPolicyResult.Status.NO_CHANGE;
		return new IndexPolicyResult(policy, status, tables, items, all);
	}

	/**
	 * @return why the database cannot run the settings of the policy, or
	 *         {@code null}
	 */
	public static String invalidSettings(IndexPolicy policy, IndexEnvironment environment) {
		String invalid = policy.invalidCombination();
		if (invalid != null || environment.rebuildOptions()) {
			return invalid;
		}
		List<String> names = new ArrayList<>();
		if (policy.rebuild().maxDop() != null) {
			names.add("maxDop");
		}
		if (policy.rebuild().sortInTempdb()) {
			names.add("sortInTempdb");
		}
		if (policy.rebuild().waitAtLowPriority() != null) {
			names.add("waitAtLowPriority");
		}
		return names.isEmpty() ? null
				: "rebuild." + String.join(", rebuild.", names) + ": not available on " + environment.product();
	}

	/** A policy the database cannot plan. */
	public static IndexPolicyResult unsupported(IndexPolicy policy, String reason) {
		return new IndexPolicyResult(policy, IndexPolicyResult.Status.UNSUPPORTED, List.of(), List.of(),
				List.of(IndexPlanIssue.error(IndexPlanIssue.Code.UNSUPPORTED, reason)));
	}

	/**
	 * Decides for one index partition.
	 */
	public static IndexPlanItem decide(IndexPolicy policy, IndexEnvironment environment, IndexMeasurement m) {
		String excluded = exclusion(m, policy.strategy() == IndexPolicy.Strategy.REBUILD);
		if (excluded != null) {
			return new IndexPlanItem(m, Action.EXCLUDED, false, false, null, null, List.of(excluded));
		}
		if (m.measurementRows() != 1) {
			return new IndexPlanItem(m, Action.INVALID, false, false, null, null,
					List.of(m.measurementRows() + " leaf IN_ROW_DATA rows were measured; exactly 1 is expected"));
		}
		if (policy.strategy() == IndexPolicy.Strategy.REBUILD) {
			return rebuild(policy, environment, m, "strategy: REBUILD (no fragmentation or page threshold)",
					new ArrayList<>(), false);
		}
		if (m.pageCount() < policy.minPageCount()) {
			return new IndexPlanItem(m, Action.NONE, false, false, null,
					"pageCount " + m.pageCount() + " < minPageCount " + policy.minPageCount(), List.of());
		}
		double fragmentation = m.fragmentation();
		if (fragmentation < policy.reorganizeFrom()) {
			return new IndexPlanItem(m, Action.NONE, false, false, null,
					"fragmentation " + number(fragmentation) + " < reorganizeFrom " + number(policy.reorganizeFrom()),
					List.of());
		}
		List<String> reasons = new ArrayList<>();
		if (fragmentation < policy.rebuildFrom()) {
			String rule = "reorganizeFrom " + number(policy.reorganizeFrom()) + " <= fragmentation "
					+ number(fragmentation) + " < rebuildFrom " + number(policy.rebuildFrom());
			if (!environment.reorganize()) {
				reasons.add(environment.product() + " has no REORGANIZE; only rebuildFrom starts an operation");
				return new IndexPlanItem(m, Action.SKIPPED, false, false, null, rule, reasons);
			}
			if (m.allowPageLocks()) {
				return new IndexPlanItem(m, Action.REORGANIZE, false, false, null, rule, reasons);
			}
			reasons.add("ALLOW_PAGE_LOCKS = OFF: REORGANIZE is not possible");
			IndexPlanItem rebuild = rebuild(policy, environment, m, rule, reasons, false);
			if (rebuild.action() == Action.REBUILD && rebuild.online()) {
				return rebuild;
			}
			// a REORGANIZE never becomes an offline rebuild
			List<String> skipped = new ArrayList<>(rebuild.reasons());
			skipped.add("REBUILD is not possible online either");
			return new IndexPlanItem(m, Action.SKIPPED, false, false, null, rule, skipped);
		}
		String rule = "fragmentation " + number(fragmentation) + " >= rebuildFrom " + number(policy.rebuildFrom());
		return rebuild(policy, environment, m, rule, reasons, true);
	}

	private static IndexPlanItem rebuild(IndexPolicy policy, IndexEnvironment environment, IndexMeasurement m,
			String rule, List<String> reasons, boolean fallbackToReorganize) {
		IndexPolicy.Rebuild settings = policy.rebuild();
		String offlineReason = onlineProblem(environment, m);
		Action fallback = settings.offlineFallback() == OfflineFallback.REORGANIZE
				&& environment.reorganize() && m.allowPageLocks() && fallbackToReorganize ? Action.REORGANIZE : Action.SKIPPED;
		boolean online;
		Action offlineFallback = null;
		if (settings.online() == Online.OFF) {
			online = false;
			reasons.add("online: OFF");
		} else if (offlineReason == null) {
			online = true;
		} else if (settings.online() == Online.REQUIRED) {
			reasons.add(offlineReason + "; online: REQUIRED, so offlineFallback " + settings.offlineFallback()
					+ (fallback == Action.SKIPPED && settings.offlineFallback() == OfflineFallback.REORGANIZE
							? environment.reorganize() ? " (not possible: ALLOW_PAGE_LOCKS = OFF)"
									: " (not possible: " + environment.product() + " has no REORGANIZE)"
							: ""));
			return new IndexPlanItem(m, fallback, false, false, null, rule, reasons);
		} else {
			online = false;
			offlineFallback = fallback;
			reasons.add(offlineReason + "; online: PREFERRED, so offline when INDEX_REBUILD_OFFLINE is allowed");
		}
		if (settings.online() == Online.OFF) {
			offlineFallback = null;
		}
		boolean resumable = false;
		if (settings.resumable() != Resumable.OFF && !settings.sortInTempdb()) {
			String resumableProblem = !online ? "the rebuild is offline"
					: !environment.resumable()
							? environment.product() + " " + environment.majorVersion() + " has no resumable rebuild"
							: m.resumableRestriction();
			if (resumableProblem == null) {
				resumable = true;
			} else if (settings.resumable() == Resumable.REQUIRED) {
				reasons.add("resumable: REQUIRED, but " + resumableProblem);
				return new IndexPlanItem(m, Action.UNSUPPORTED, false, false, null, rule, reasons);
			} else {
				reasons.add("not resumable: " + resumableProblem);
			}
		}
		return new IndexPlanItem(m, Action.REBUILD, online, resumable, offlineFallback, rule, reasons);
	}

	/**
	 * @return why the index partition cannot be rebuilt online, or {@code null}
	 */
	static String onlineProblem(IndexEnvironment environment, IndexMeasurement m) {
		if (!environment.online()) {
			return environment.product() + " " + environment.majorVersion()
					+ " has no online rebuild in this version or edition";
		}
		if (m.legacyLob()) {
			return "the index has text, ntext or image data";
		}
		if (m.maxLob() && !environment.onlineMaxLob()) {
			return "the index has (max) or xml data, which " + environment.product() + " " + environment.majorVersion()
					+ " cannot rebuild online";
		}
		if (m.partitioned() && !environment.onlineSinglePartition()) {
			return environment.product() + " " + environment.majorVersion()
					+ " cannot rebuild a single partition online";
		}
		return null;
	}

	private static String exclusion(IndexMeasurement m, boolean explicitRebuild) {
		if (m.hypothetical()) {
			return "hypothetical index";
		}
		if (m.memoryOptimized()) {
			return "memory-optimized table";
		}
		if (m.disabled()) {
			return "disabled or invalid index: REBUILD would enable it again";
		}
		return switch (m.kind()) {
		case TABLE -> explicitRebuild ? null : "whole-table rebuild requires strategy: REBUILD";
		case HEAP -> "heap: not an index";
		case COLUMNSTORE -> "columnstore index: needs row-group rules";
		case CLUSTERED, NONCLUSTERED -> m.measured() || explicitRebuild ? null : "not measured";
		case XML, SPATIAL, HASH, OTHER -> m.kind().name().toLowerCase(Locale.ROOT) + " index: different maintenance rules";
		};
	}

	private static String number(double value) {
		return String.format(Locale.ROOT, "%.1f", value);
	}

	/** The index kinds and whole-table units eligible for maintenance. */
	public static boolean maintainable(IndexKind kind) {
		return switch (kind) {
		case CLUSTERED, NONCLUSTERED, TABLE -> true;
		case HEAP, COLUMNSTORE, XML, SPATIAL, HASH, OTHER -> false;
		};
	}
}
