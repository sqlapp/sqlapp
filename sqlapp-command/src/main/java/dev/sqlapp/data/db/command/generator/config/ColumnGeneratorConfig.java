/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator.config;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy;
import dev.sqlapp.data.db.command.generator.testdata.TestDataProviders;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.CommonUtils;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

/**
 * カラム設定
 */
@Getter
@Setter
@ToString
public class ColumnGeneratorConfig {
	/** 名前 */
	@JsonProperty(index = 0)
	private String name;
	/** データ型 */
	@JsonProperty(index = 1)
	private DataType dataType;
	/** 生成タイプ */
	@JsonProperty(index = 2)
	private String lookupGroup;
	/**
	 * Test data generator such as {@code person.fullName}, or
	 * {@code address.city@shipping} for a second, independent group of values in the
	 * same row. It needs a {@code TestDataProvider} on the class path.
	 */
	@JsonProperty(index = 3)
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private String generator;
	/** 開始値 */
	@JsonProperty(index = 4)
	private String minValue;
	/**
	 * 最大値（この値を含まない）。Exclusive upper bound. A generated value that reaches it wraps
	 * around to minValue (or to the first generated value when minValue is not
	 * set).
	 */
	@JsonProperty(index = 5)
	private String maxValue;
	/** 次の値の式 */
	@JsonProperty(index = 6)
	private String nextValue;
	/** 値のフォーマット式 */
	@JsonProperty(index = 7)
	private String formatExpression;
	/** 値のバリエーション */
	@JsonProperty(index = 8)
	private List<Object> values;
	/** Optional probability (0.0 to 1.0) of emitting null for this column. */
	@JsonProperty(index = 9)
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Double nullRate;
	/** Optional selection strategy for {@code values} (defaults to cyclic NEXT_VALUE). */
	@JsonProperty(index = 10)
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private ValueSelectStrategy valueSelectionStrategy;
	/** Optional non-negative weights matching {@code values} for weighted random selection. */
	@JsonProperty(index = 11)
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private List<Number> valueWeights;
	/** 開始値(SQL) */
	@JsonIgnore
	private Object startValueObject;
	/** 最小値(オブジェクト) */
	@JsonIgnore
	private Object minValueObject;
	/** 最大値(オブジェクト) */
	@JsonIgnore
	private Object maxValueObject;
	@JsonIgnore
	private QueryGeneratorConfig queryGeneratorConfig;
	@JsonIgnore
	private FileGeneratorConfig fileGeneratorConfig;
	@JsonIgnore
	@ToString.Exclude
	private TestDataProviders.Generator resolvedGenerator;
	@JsonIgnore
	private Column column;
	@JsonIgnore
	private boolean primaryKeyOrIdentityColumn;
	@JsonIgnore
	private boolean primaryKeyAndForeignKeyColumn;
	@JsonIgnore
	private Random nullRateRandom;
	@JsonIgnore
	private Random valueSelectionRandom;
	@JsonIgnore
	private long[] cumulativeValueWeights;
	@JsonIgnore
	private long totalValueWeight;

	/**
	 * Initializes per-run random streams and cumulative weight tables for
	 * declarative {@code nullRate} and {@code values} selection.
	 */
	public void initializeSelectionState(TableGeneratorConfig tableConfig) {
		nullRateRandom = nullRate != null ? tableConfig.createSelectionRandom("ColumnNullRate:" + name) : null;
		valueSelectionRandom = null;
		cumulativeValueWeights = null;
		totalValueWeight = 0;
		if (CommonUtils.isEmpty(values)) {
			return;
		}
		if (!CommonUtils.isEmpty(valueWeights)) {
			valueSelectionRandom = tableConfig.createSelectionRandom("ColumnValues:" + name);
			cumulativeValueWeights = new long[valueWeights.size()];
			long sum = 0;
			for (int i = 0; i < valueWeights.size(); i++) {
				long weight = toWeight(valueWeights.get(i), i);
				try {
					sum = Math.addExact(sum, weight);
				} catch (ArithmeticException e) {
					throw new IllegalArgumentException("Column " + name + ": total valueWeights exceeds long range", e);
				}
				cumulativeValueWeights[i] = sum;
			}
			if (sum == 0) {
				throw new IllegalArgumentException(
						"Column " + name + ": at least one positive weight is required in valueWeights");
			}
			totalValueWeight = sum;
		} else if (valueSelectionStrategy == ValueSelectStrategy.RANDOM) {
			valueSelectionRandom = tableConfig.createSelectionRandom("ColumnValues:" + name);
		}
	}

	private long toWeight(Number value, int index) {
		if (value == null) {
			return 1;
		}
		try {
			BigDecimal bd = new BigDecimal(value.toString());
			if (bd.signum() < 0 || bd.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
				throw new IllegalArgumentException("Weight must be finite and between 0 and Long.MAX_VALUE");
			}
			return bd.longValue();
		} catch (RuntimeException e) {
			throw new IllegalArgumentException(
					"Column " + name + ": invalid valueWeights[" + index + "]=" + value
							+ ". Expected a finite number between 0 and Long.MAX_VALUE",
					e);
		}
	}

	@JsonIgnore
	public boolean shouldEmitNull() {
		if (nullRate == null || nullRate <= 0.0d) {
			return false;
		}
		if (nullRate >= 1.0d) {
			return true;
		}
		final Random random = nullRateRandom != null ? nullRateRandom : new Random();
		return random.nextDouble() < nullRate;
	}

	/**
	 * 値をインデックスを指定して取得します。
	 * 
	 * @param i
	 * @return 値
	 */
	@JsonIgnore
	public Optional<Object> getValue(int i) {
		if (CommonUtils.isEmpty(values)) {
			return Optional.empty();
		}
		if (cumulativeValueWeights != null && totalValueWeight > 0) {
			final Random random = valueSelectionRandom != null ? valueSelectionRandom : new Random();
			final long key = random.nextLong(totalValueWeight);
			int low = 0;
			int high = cumulativeValueWeights.length;
			while (low < high) {
				int mid = (low + high) >>> 1;
				if (cumulativeValueWeights[mid] <= key) {
					low = mid + 1;
				} else {
					high = mid;
				}
			}
			return Optional.ofNullable(values.get(low));
		}
		if (valueSelectionStrategy == ValueSelectStrategy.RANDOM) {
			final Random random = valueSelectionRandom != null ? valueSelectionRandom : new Random();
			return Optional.ofNullable(values.get(random.nextInt(values.size())));
		}
		int size = values.size();
		int pos = i % size;
		Object value = values.get(pos);
		return Optional.ofNullable(value);
	}
}
