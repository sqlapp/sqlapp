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

package dev.sqlapp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class SimpleBeanWrapperTest {

	@Test
	public void testSimpleBeanWrapper1() {
		SimpleBeanWrapper utils = new SimpleBeanWrapper(Bean.class.getName());
		final Bean interval1 = new Bean(2011, 2, 23);
		final Bean interval2 = new Bean(0, 0, 0);
		utils.setValue(interval2, "years", 2011);
		utils.setValue(interval2, "months", 2);
		utils.setValue(interval2, "days", 23);
		assertEquals(interval1, interval2);
	}

	@Test
	public void testSimpleBeanWrapper2() {
		SimpleBeanWrapper utils = new SimpleBeanWrapper(Bean.class.getName());
		final Bean interval1 = new Bean(2011, 2, 23);
		final Bean interval2 = new Bean(0, 0, 0);
		utils.invoke(interval2, "setYears", 2011);
		utils.invoke(interval2, "setMonths", 2);
		utils.invoke(interval2, "setDays", 23);
		assertEquals(interval1, interval2);
	}

	@Test
	public void testSimpleBeanWrapper3() {
		SimpleBeanWrapper utils = new SimpleBeanWrapper(Bean.class.getName());
		final Bean interval1 = new Bean(2011, 2, 23);
		final Bean interval2 = new Bean(0, 0, 0);
		utils.invoke(interval2, "setYears", "2011");
		utils.invoke(interval2, "setMonths", 2.0d);
		utils.invoke(interval2, "setDays", 23L);
		assertEquals(interval1, interval2);
	}


	public static class Bean {
		private int years;
		private int months;
		private int days;

		public Bean(final int years, final int months, final int days) {
			this.years = years;
			this.months = months;
			this.days = days;
		}

		public int getYears() {
			return years;
		}

		public void setYears(final int years) {
			this.years = years;
		}

		public int getMonths() {
			return months;
		}

		public void setMonths(final int months) {
			this.months = months;
		}

		public int getDays() {
			return days;
		}

		public void setDays(final int days) {
			this.days = days;
		}

		@Override
		public boolean equals(final Object obj) {
			return obj instanceof Bean other && years == other.years && months == other.months && days == other.days;
		}

		@Override
		public int hashCode() {
			return java.util.Objects.hash(years, months, days);
		}
	}
}
