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

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.function.Supplier;

import dev.sqlapp.data.geometry.Point;

/**
 * PointType Converter
 * 
 * @author SATOH
 *
 */
public class PointConverter extends AbstractConverter<Point> implements Supplier<Point> {


	@Override
	public Point convertObject(Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (isEmpty(value)) {
			return getDefaultValue();
		} else if (value instanceof org.geolatte.geom.Geometry<?> geometry) {
			return SpatialGeometryConversions.fromSpatial(geometry, Point.class);
		} else if (value instanceof Point) {
			return (Point) value;
		}
		Point obj = new Point();
		obj.setValue(value.toString());
		return obj;
	}

	@Override
	public String format(Point value) {
		if (value == null) {
			return null;
		}
		return value.toString();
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
		if (!(obj instanceof PointConverter)) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	public Point copy(Object obj) {
		if (obj == null) {
			return null;
		}
		final Point converted = convertObject(obj);
		return converted == null ? null : converted.clone();
	}

	@Override
	public Point get() {
		return new Point();
	}
}
