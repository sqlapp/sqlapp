/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.ClusteringMode;

public interface ClusteringModeProperty<T> {
	ClusteringMode getClusteringMode();

	T setClusteringMode(ClusteringMode value);
}
