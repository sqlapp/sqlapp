/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.DistributionType;

public interface DistributionTypeProperty<T> {
	DistributionType getDistributionType();

	T setDistributionType(DistributionType value);
}
