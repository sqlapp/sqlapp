/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.schemas.properties.object;

import dev.sqlapp.data.schemas.TemporalPeriodCollection;

public interface TemporalPeriodsProperty<T> extends TemporalPeriodsGetter {

	T setTemporalPeriods(TemporalPeriodCollection value);
}
