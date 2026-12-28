package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.TemporalPeriodType;

public interface PeriodTypeProperty<T> {
	TemporalPeriodType getPeriodType();

	T setPeriodType(TemporalPeriodType value);
}
