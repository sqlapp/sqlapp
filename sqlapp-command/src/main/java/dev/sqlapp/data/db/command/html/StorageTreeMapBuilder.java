/*
 * Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com>
 * This file is part of sqlapp-command, licensed under the GNU Lesser General
 * Public License, version 3 or later. See the repository LICENSE file.
 */
package dev.sqlapp.data.db.command.html;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbInfo;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ObjectStatistics;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Extracts table and index storage sizes and fragmentation rates from a
 * {@link Catalog} for the HTML storage TreeMap view.
 */
final class StorageTreeMapBuilder {

	private static final String[] EXPLICIT_FRAGMENTATION_KEYS = {
			"FRAGMENTATION",
			"avg_fragmentation_in_percent",
			"fragmentation_percent",
			"fragmentation_ratio"
	};

	private StorageTreeMapBuilder() {
	}

	record FragmentationInfo(double percent, String source) {
	}

	record StorageItem(
			String kind,
			String schema,
			String table,
			String tableLogical,
			String name,
			String logicalName,
			boolean aggregateIndex,
			long bytes,
			Long rows,
			Double fragmentation,
			String fragmentationSource,
			String url) {

		Map<String, Object> toMap() {
			Map<String, Object> map = new LinkedHashMap<>();
			map.put("kind", kind);
			map.put("schema", schema == null ? "" : schema);
			map.put("table", table);
			if (!CommonUtils.isEmpty(tableLogical)) {
				map.put("tableLogical", tableLogical);
			}
			map.put("name", name);
			if (!CommonUtils.isEmpty(logicalName)) {
				map.put("logicalName", logicalName);
			}
			if (aggregateIndex) {
				map.put("aggregateIndex", true);
			}
			map.put("bytes", bytes);
			if (rows != null) {
				map.put("rows", rows);
			}
			if (fragmentation != null) {
				map.put("fragmentation", fragmentation);
				if (fragmentationSource != null) {
					map.put("fragmentationSource", fragmentationSource);
				}
			}
			map.put("url", url);
			return map;
		}
	}

	static boolean hasSizeData(Catalog catalog) {
		if (catalog == null) {
			return false;
		}
		for (Schema schema : catalog.getSchemas()) {
			for (Table table : schema.getTables()) {
				if (resolveTableBytes(table) > 0) {
					return true;
				}
				for (Index index : table.getIndexes()) {
					if (resolveIndexBytes(index) > 0) {
						return true;
					}
				}
				Long tableIndexBytes = ObjectStatistics.totalIndexBytes(table);
				if (tableIndexBytes != null && tableIndexBytes > 0) {
					return true;
				}
			}
		}
		return false;
	}

	static List<StorageItem> build(Catalog catalog) {
		List<StorageItem> items = new ArrayList<>();
		if (catalog == null) {
			return items;
		}
		for (Schema schema : catalog.getSchemas()) {
			for (Table table : schema.getTables()) {
				String tableUrl = "tables/" + HtmlUtils.objectFullPath(table) + ".html";
				String schemaName = CommonUtils.coalesce(table.getSchemaName(), schema.getName(), "");
				String tableLogical = CommonUtils.isEmpty(table.getDisplayName()) ? null : table.getDisplayName();
				Long rows = ObjectStatistics.totalRowCount(table);
				FragmentationInfo tableFrag = resolveTableFragmentation(table);

				long tableBytes = resolveTableBytes(table);
				if (tableBytes > 0) {
					items.add(new StorageItem(
							"table",
							schemaName,
							table.getName(),
							tableLogical,
							table.getName(),
							tableLogical,
							false,
							tableBytes,
							rows,
							tableFrag == null ? null : round2(tableFrag.percent()),
							tableFrag == null ? null : tableFrag.source(),
							tableUrl));
				}

				boolean hasPerIndexSize = false;
				for (Index index : table.getIndexes()) {
					long indexBytes = resolveIndexBytes(index);
					if (indexBytes <= 0) {
						continue;
					}
					hasPerIndexSize = true;
					FragmentationInfo indexFrag = resolveIndexFragmentation(index);
					String indexLogical = CommonUtils.isEmpty(index.getDisplayName()) ? null : index.getDisplayName();
					items.add(new StorageItem(
							"index",
							schemaName,
							table.getName(),
							tableLogical,
							index.getName(),
							indexLogical,
							false,
							indexBytes,
							index.getStatistics().getRowCount(),
							indexFrag == null ? null : round2(indexFrag.percent()),
							indexFrag == null ? null : indexFrag.source(),
							tableUrl));
				}

				if (!hasPerIndexSize) {
					Long tableIndexBytes = ObjectStatistics.totalIndexBytes(table);
					if (tableIndexBytes != null && tableIndexBytes > 0) {
						items.add(new StorageItem(
								"index",
								schemaName,
								table.getName(),
								tableLogical,
								table.getName(),
								tableLogical,
								true,
								tableIndexBytes,
								null,
								tableFrag == null ? null : round2(tableFrag.percent()),
								tableFrag == null ? null : tableFrag.source(),
								tableUrl));
					}
				}
			}
		}
		items.sort(Comparator.comparingLong(StorageItem::bytes).reversed()
				.thenComparing(StorageItem::schema, Comparator.nullsFirst(String::compareTo))
				.thenComparing(StorageItem::table, Comparator.nullsFirst(String::compareTo))
				.thenComparing(StorageItem::kind)
				.thenComparing(StorageItem::name, Comparator.nullsFirst(String::compareTo)));
		return items;
	}

	static String toSafeJson(Catalog catalog) {
		List<Map<String, Object>> list = build(catalog).stream().map(StorageItem::toMap).toList();
		return toSafeJsonObject(list, "[]");
	}

	static String toSafeI18nJson() {
		Map<String, String> map = new LinkedHashMap<>();
		map.put("table", HtmlUtils.getMessage("Table"));
		map.put("index", HtmlUtils.getMessage("Index"));
		map.put("indexes", HtmlUtils.getMessage("Indexes"));
		map.put("schema", HtmlUtils.getMessage("Schema"));
		map.put("size", HtmlUtils.getMessage("StorageSize"));
		map.put("rows", HtmlUtils.getMessage("Rows"));
		map.put("fragmentation", HtmlUtils.getMessage("StorageFragmentation"));
		map.put("na", HtmlUtils.getMessage("StorageFragmentationNA"));
		map.put("total", HtmlUtils.getMessage("StorageTotal"));
		map.put("tablesSize", HtmlUtils.getMessage("Tables"));
		map.put("indexesSize", HtmlUtils.getMessage("Indexes"));
		map.put("highFrag", HtmlUtils.getMessage("StorageHighFragmentation"));
		map.put("noData", HtmlUtils.getMessage("StorageNoMatch"));
		map.put("logical", HtmlUtils.getMessage("DiagramLogical"));
		return toSafeJsonObject(map, "{}");
	}

	private static String toSafeJsonObject(Object obj, String fallback) {
		String json = HtmlUtils.toJson(obj);
		if (json == null) {
			return fallback;
		}
		return json.replace("</", "<\\/").replace("<!--", "<\\!--");
	}

	private static long resolveTableBytes(Table table) {
		Long dataBytes = ObjectStatistics.totalDataBytes(table);
		long lobBytes = positiveOrZero(ObjectStatistics.totalLobBytes(table));
		if (dataBytes != null && dataBytes > 0) {
			return dataBytes + lobBytes;
		}
		Long allocatedBytes = ObjectStatistics.totalAllocatedBytes(table);
		if (allocatedBytes != null && allocatedBytes > 0) {
			return allocatedBytes;
		}
		return lobBytes;
	}

	private static long resolveIndexBytes(Index index) {
		Long dataBytes = index.getStatistics().getDataBytes();
		if (dataBytes != null && dataBytes > 0) {
			return dataBytes;
		}
		Long allocatedBytes = index.getStatistics().getAllocatedBytes();
		if (allocatedBytes != null && allocatedBytes > 0) {
			return allocatedBytes;
		}
		return 0L;
	}

	private static FragmentationInfo resolveTableFragmentation(Table table) {
		FragmentationInfo explicit = readExplicitFragmentation(table.getStatistics());
		if (explicit != null) {
			return explicit;
		}
		Long dataFree = sumStatisticLong(table, "DATA_FREE");
		if (dataFree != null && dataFree >= 0) {
			long dataBytes = positiveOrZero(ObjectStatistics.totalDataBytes(table));
			long indexBytes = positiveOrZero(ObjectStatistics.totalIndexBytes(table));
			long total = dataBytes + indexBytes + dataFree;
			if (total > 0) {
				return new FragmentationInfo(clampPercent(dataFree * 100.0 / total), "DATA_FREE");
			}
		}
		Long deadTup = sumStatisticLong(table, "n_dead_tup");
		if (deadTup != null && deadTup >= 0) {
			Long liveTup = ObjectStatistics.totalRowCount(table);
			if (liveTup != null && liveTup >= 0 && (liveTup + deadTup) > 0) {
				return new FragmentationInfo(clampPercent(deadTup * 100.0 / (liveTup + deadTup)), "n_dead_tup");
			}
		}
		Long allocated = ObjectStatistics.totalAllocatedBytes(table);
		Long used = ObjectStatistics.totalDataBytes(table);
		if (allocated != null && allocated > 0 && used != null && used >= 0 && allocated >= used) {
			return new FragmentationInfo(clampPercent((allocated - used) * 100.0 / allocated), "ALLOCATED_LENGTH");
		}
		return null;
	}

	private static FragmentationInfo resolveIndexFragmentation(Index index) {
		FragmentationInfo explicit = readExplicitFragmentation(index.getStatistics());
		if (explicit != null) {
			return explicit;
		}
		Long allocated = index.getStatistics().getAllocatedBytes();
		Long used = index.getStatistics().getDataBytes();
		if (allocated != null && allocated > 0 && used != null && used >= 0 && allocated >= used) {
			return new FragmentationInfo(clampPercent((allocated - used) * 100.0 / allocated), "ALLOCATED_LENGTH");
		}
		return null;
	}

	private static FragmentationInfo readExplicitFragmentation(DbInfo stats) {
		if (stats == null || stats.isEmpty()) {
			return null;
		}
		for (String key : EXPLICIT_FRAGMENTATION_KEYS) {
			Double value = getDouble(stats, key);
			if (value != null && Double.isFinite(value) && value >= 0.0) {
				return new FragmentationInfo(clampPercent(value), key);
			}
		}
		return null;
	}

	private static Long sumStatisticLong(Table table, String key) {
		Long own = getLong(table.getStatistics(), key);
		if (own != null && own >= 0) {
			return own;
		}
		Partitioning partitioning = table.getPartitioning();
		if (partitioning != null) {
			Long sum = null;
			for (Partition partition : partitioning.getPartitions()) {
				Long value = getLong(partition.getStatistics(), key);
				if (value != null && value >= 0) {
					sum = sum == null ? value : sum + value;
				}
			}
			if (sum == null) {
				for (Table partTable : partitioning.getPartitionTables()) {
					Long value = sumStatisticLong(partTable, key);
					if (value != null && value >= 0) {
						sum = sum == null ? value : sum + value;
					}
				}
			}
			return sum;
		}
		return null;
	}

	private static Long getLong(DbInfo stats, String key) {
		if (stats == null) {
			return null;
		}
		String raw = stats.get(key);
		if (CommonUtils.isEmpty(raw)) {
			return null;
		}
		try {
			return Long.valueOf(raw.trim());
		} catch (NumberFormatException e) {
			try {
				double d = Double.parseDouble(raw.trim());
				return Double.isFinite(d) ? (long) d : null;
			} catch (NumberFormatException ex) {
				return null;
			}
		}
	}

	private static Double getDouble(DbInfo stats, String key) {
		if (stats == null) {
			return null;
		}
		String raw = stats.get(key);
		if (CommonUtils.isEmpty(raw)) {
			return null;
		}
		try {
			return Double.valueOf(raw.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static long positiveOrZero(Long value) {
		return value != null && value > 0 ? value : 0L;
	}

	private static double clampPercent(double value) {
		return Math.max(0.0, Math.min(100.0, value));
	}

	private static double round2(double value) {
		return Math.round(value * 100.0) / 100.0;
	}
}
