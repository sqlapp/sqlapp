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

package dev.sqlapp.util.iterator;

import java.sql.Date;

import dev.sqlapp.data.interval.IntervalValue;

/**
 * For文の代わりに使用する<code>java.util.Date</code>のIterator
 * 
 * @author satoh
 *
 */
final class SqlDateIntervalIterator extends AbstractObjectIterator<Date, IntervalValue> {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	/**
	 * 開始、終了、ステップを指定するコンストラクタ
	 * 
	 * @param start 開始
	 * @param end   終了
	 * @param step  ステップ
	 */
	public SqlDateIntervalIterator(final Date start, final Date end, final IntervalValue step) {
		super(start, end, step);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.util.Iterator#hasNext()
	 */
	@Override
	public boolean hasNext() {
		return hasNextInDirection(IntervalSteps.isPositive(step));
	}

	@Override
	protected Date getNext() {
		return new Date(IntervalSteps.add((java.util.Date) start, step, this.count).getTime());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#clone()
	 */
	@Override
	public SqlDateIntervalIterator clone() {
		SqlDateIntervalIterator clone = new SqlDateIntervalIterator(this.start, this.end, this.step);
		return clone;
	}
}
