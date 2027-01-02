/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.db.command.generator.testdata;

import java.time.LocalDate;
import java.util.Random;

/**
 * Identifies one generated row for a {@link TestDataProvider}. Everything a
 * provider derives from it is reproducible when the generator runs with a
 * {@code randomSeed}.
 *
 * @param rowSeed random seed of this row
 * @param index   zero-based index of the row among the rows generated for the
 *                table in this run
 * @param runSeed random value that is the same for all rows of the table in
 *                this run
 * @param baseDate date that relative dates, such as an expiry date, start from:
 *                the configured {@code baseTime}, or today
 */
public record TestDataContext(long rowSeed, long index, long runSeed, LocalDate baseDate) {

	private static final long MAX_UNIQUE_BOUND = 100_000_000_000_000L;
	private static final long UNIQUE_STEP = 48271L;

	/**
	 * Creates an independent random source for one part of the row. Using one
	 * source for each part (for example {@code "person"} and {@code "address"})
	 * keeps the values of a column independent of the other configured columns.
	 *
	 * @param part name of the part
	 * @return random source that is the same for every call with this part
	 */
	public Random random(final String part) {
		return new Random(mix(rowSeed, part));
	}

	/**
	 * Returns a number from 0 (inclusive) to {@code bound} (exclusive) that is
	 * different for the first {@code bound} rows of the run.
	 *
	 * @param part  name of the part; different parts give unrelated numbers
	 * @param bound exclusive upper bound, such as a power of 10 or 36; at most 10 to the
	 *              power of 14 and not a multiple of 48271
	 * @return unique number
	 */
	public long uniqueNumber(final String part, final long bound) {
		if (bound <= 0 || bound > MAX_UNIQUE_BOUND || bound % UNIQUE_STEP == 0) {
			throw new IllegalArgumentException("Unsupported bound: " + bound);
		}
		final long offset = Math.floorMod(new Random(mix(runSeed, part)).nextLong(), bound);
		// UNIQUE_STEP is a prime that does not divide the bound, so this is a
		// permutation of the indexes below the bound.
		return (Math.floorMod(index, bound) * UNIQUE_STEP + offset) % bound;
	}

	/**
	 * Returns the context of an independent second data set in the same row.
	 *
	 * @param group group name; an empty name returns this context
	 * @return context of the group
	 */
	public TestDataContext group(final String group) {
		return group.isEmpty() ? this : new TestDataContext(mix(rowSeed, group), index, mix(runSeed, group), baseDate);
	}

	private static long mix(final long seed, final String text) {
		long value = seed;
		for (int i = 0; i < text.length(); i++) {
			value = value * 31 + text.charAt(i);
		}
		// SplitMix64 finalizer: similar seeds must not give similar sequences.
		value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
		value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
		return value ^ (value >>> 31);
	}
}
