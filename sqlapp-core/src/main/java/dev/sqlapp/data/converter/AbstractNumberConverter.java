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

package dev.sqlapp.data.converter;

import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.CommonUtils.eq;

import java.text.DecimalFormat;
import java.text.NumberFormat;
import java.text.ParseException;
import java.text.ParsePosition;

/**
 * @author SATOH
 *
 */
public abstract class AbstractNumberConverter<T> extends AbstractConverter<T> {

	/**
	 * number format
	 */
	private NumberFormat numberFormat = null;

	protected synchronized Number parse(String value) {
		final ParsePosition position = new ParsePosition(0);
		final Number number = numberFormat.parse(value, position);
		// NumberFormat stops at the first unknown character ("12abc" would be 12)
		if (number == null || position.getIndex() != value.length()) {
			throw new ConverterException("Cannot parse number: " + value,
					new ParseException(value, Math.max(position.getErrorIndex(), position.getIndex())));
		}
		return number;
	}

	public synchronized String format(Number value) {
		return numberFormat.format(value);
	}

	public NumberFormat getNumberFormat() {
		if (numberFormat == null) {
			return null;
		}
		return isFrozen() ? (NumberFormat) numberFormat.clone() : numberFormat;
	}

	protected final NumberFormat getNumberFormatInternal() {
		return numberFormat;
	}

	public void setNumberFormat(NumberFormat numberFormat) {
		checkMutable();
		// Copy before changing parsing settings; the caller owns its format.
		this.numberFormat = numberFormat == null ? null : (NumberFormat) numberFormat.clone();
		if (this.numberFormat != null) {
			// Read the fraction as well, then let the target converter truncate it.
			this.numberFormat.setParseIntegerOnly(false);
			if (getParseIntegerOnly() && this.numberFormat instanceof DecimalFormat format) {
				// Parsing through double can round an in-range Long past its boundary.
				format.setParseBigDecimal(true);
			}
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof AbstractNumberConverter)) {
			return false;
		}
		AbstractNumberConverter<?> con = cast(obj);
		if (!eq(this.numberFormat, con.numberFormat)) {
			return false;
		}
		return true;
	}

	/** Whether the target is integral and needs exact decimal parsing before truncation. */
	protected abstract boolean getParseIntegerOnly();

	protected String trim(String text) {
		String val = text.trim();
		if (val.length() > 1 && val.charAt(0) == '+'
				&& ((val.charAt(1) >= '0' && val.charAt(1) <= '9') || val.charAt(1) == '.')) {
			return val.substring(1);
		}
		return val;
	}
}
