/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties.object;

import dev.sqlapp.data.schemas.Distribution;

public interface DistributionProperty<T> {
	Distribution getDistribution();

	T setDistribution(Distribution value);
}
