package dev.sqlapp.data.schemas.properties;

/** Whether existing rows are confirmed valid; null means unspecified or unknown. */
public interface ValidatedProperty<T> {

	Boolean getValidated();

	T setValidated(Boolean value);
}
