package dev.sqlapp.data.schemas.properties;

/** Whether a CHECK or NOT NULL constraint is excluded from inheritance. */
public interface NoInheritProperty<T> {

	boolean isNoInherit();

	T setNoInherit(boolean value);
}
