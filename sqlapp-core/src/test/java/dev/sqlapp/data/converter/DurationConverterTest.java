/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

/**
* Copyright 2017 tatsuo satoh
*/
package dev.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Period;
import java.time.chrono.JapaneseChronology;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import dev.sqlapp.data.interval.IntervalValue;

class DurationConverterTest {

	@Test
	void test() {
		final DurationConverter converter = new DurationConverter();
		final Duration p = Duration.ofSeconds(253);
		assertEquals("PT4M13S", p.toString());
		final Duration p2 = converter.convertObject(p.toString());
		assertEquals(p, p2);
		final Duration p3 = converter.convertObject("Interval 4:13 minute to second");
		assertEquals(p3, p2);
		final Duration p4 = converter.convertObject("Interval '10 12:4:13' day to second");
		assertEquals("PT252H4M13S", p4.toString());// 日数も時間に含める
		final Duration p5 = converter.convertObject("Interval '12:4:13' hour to second");
		assertEquals("PT12H4M13S", p5.toString());
		assertEquals(p4, p5.plusDays(10));
	}

	@ParameterizedTest
	@MethodSource("equivalentPeriods")
	void normalizesYearsAndMonthsAcrossInputRepresentations(final Period period, final Duration expected) {
		final Converters converters = Converters.standard();
		assertEquals(expected, converters.convertObject(period, Duration.class));
		assertEquals(expected, converters.convertObject(period.toString(), Duration.class));
		assertEquals(expected, converters.convertObject(
				new IntervalValue(period.toTotalMonths(), period.getDays(), Duration.ZERO), Duration.class));
	}

	private static Stream<Arguments> equivalentPeriods() {
		return Stream.of(
				Arguments.of(Period.ofMonths(12), Duration.ofHours(8766)),
				Arguments.of(Period.ofYears(1), Duration.ofHours(8766)),
				Arguments.of(Period.ofMonths(13), Duration.ofHours(9486)),
				Arguments.of(Period.ofMonths(-12), Duration.ofHours(-8766)),
				Arguments.of(Period.ofMonths(-13), Duration.ofHours(-9486)),
				Arguments.of(Period.of(1, -12, 0), Duration.ZERO),
				Arguments.of(Period.of(1, -13, 0), Duration.ofDays(-30)),
				Arguments.of(Period.of(-1, 13, 3), Duration.ofDays(33)),
				Arguments.of(Period.of(0, 14, -3), Duration.ofHours(10134)));
	}

	@Test
	void chronoPeriodsShareIntervalApproximation() {
		assertEquals(Duration.ofHours(8766),
				new DurationConverter().convertObject(JapaneseChronology.INSTANCE.period(0, 12, 0)));
		assertEquals(Duration.ofDays(3),
				new DurationConverter().convertObject(JapaneseChronology.INSTANCE.period(1, -12, 3)));
	}

	@Test
	void intervalApproximationKeepsDaysAndNanoseconds() {
		final IntervalValue interval = new IntervalValue(-13, 2, Duration.ofNanos(123456789));
		final Duration expected = Duration.ofHours(-9438).plusNanos(123456789);
		assertEquals(expected, new DurationConverter().convertObject(interval));
		assertEquals(expected, new DurationConverter().convertObject(interval.toString()));
	}

}
