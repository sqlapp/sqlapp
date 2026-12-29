/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins.extension;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.inject.Inject;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import dev.sqlapp.data.converter.AbstractDateConverter;
import dev.sqlapp.data.converter.AbstractJava8DateConverter;
import dev.sqlapp.data.converter.AbstractNumberConverter;
import dev.sqlapp.data.converter.BooleanConverter;
import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.NumberConverter;
import dev.sqlapp.data.converter.StringConverter;
import dev.sqlapp.data.converter.TrimModeStringConverter;
import dev.sqlapp.data.converter.ZonedDateTimeConverter;

/** Cacheable descriptions of converters, never a live converter registry. */
public abstract class ConvertersExtension {
	private final ConverterOptions date, time, timestamp, number, booleanValues, string;
	private final Map<String, ConverterOptions> types = new LinkedHashMap<>();
	private final List<ConverterRegistration> registrations = new ArrayList<>();

	@Inject public ConvertersExtension() {
		date = getObjects().newInstance(ConverterOptions.class);
		time = getObjects().newInstance(ConverterOptions.class);
		timestamp = getObjects().newInstance(ConverterOptions.class);
		number = getObjects().newInstance(ConverterOptions.class);
		booleanValues = getObjects().newInstance(ConverterOptions.class);
		string = getObjects().newInstance(ConverterOptions.class);
	}
	@Inject protected abstract ObjectFactory getObjects();
	@Input @Optional public abstract Property<Boolean> getEnumEmptyToNull();
	@Nested public ConverterOptions getDate() { return date; }
	@Nested public ConverterOptions getTime() { return time; }
	@Nested public ConverterOptions getTimestamp() { return timestamp; }
	@Nested public ConverterOptions getNumber() { return number; }
	@Nested public ConverterOptions getBooleanValues() { return booleanValues; }
	@Nested public ConverterOptions getString() { return string; }
	@Nested public Map<String, ConverterOptions> getTypes() { return Collections.unmodifiableMap(types); }
	@Nested public List<ConverterRegistration> getRegistrations() { return Collections.unmodifiableList(registrations); }
	public void date(Action<? super ConverterOptions> action) { action.execute(date); }
	public void time(Action<? super ConverterOptions> action) { action.execute(time); }
	public void timestamp(Action<? super ConverterOptions> action) { action.execute(timestamp); }
	public void number(Action<? super ConverterOptions> action) { action.execute(number); }
	public void booleanValues(Action<? super ConverterOptions> action) { action.execute(booleanValues); }
	public void string(Action<? super ConverterOptions> action) { action.execute(string); }
	public void forType(Class<?> type, Action<? super ConverterOptions> action) {
		action.execute(types.computeIfAbsent(type.getName(), key -> getObjects().newInstance(ConverterOptions.class)));
	}
	public void register(Class<?> target, Class<? extends Converter<?>> implementation) {
		register(target, implementation, Map.of());
	}
	public void register(Class<?> target, Class<? extends Converter<?>> implementation, Map<String, String> parameters) {
		registration(target, implementation.getName(), parameters, false);
	}
	public void registerFactory(Class<?> target, Class<? extends ConverterFactory> implementation, Map<String, String> parameters) {
		registration(target, implementation.getName(), parameters, true);
	}
	public void register(Class<?> target, String implementation, Map<String, String> parameters) {
		registration(target, implementation, parameters, false);
	}
	public void registerFactory(Class<?> target, String implementation, Map<String, String> parameters) {
		registration(target, implementation, parameters, true);
	}
	private void registration(Class<?> target, String implementation, Map<String, String> parameters, boolean factory) {
		if (registrations.stream().anyMatch(r -> r.getTargetType().get().equals(target.getName()))) {
			throw new IllegalArgumentException("converters: duplicate registration for " + target.getName());
		}
		ConverterRegistration registration = getObjects().newInstance(ConverterRegistration.class);
		registration.getTargetType().set(target.getName());
		registration.getImplementationClass().set(implementation);
		registration.getFactory().set(factory);
		registration.getParameters().set(parameters);
		registrations.add(registration);
	}

	public boolean hasSettings() {
		return getEnumEmptyToNull().isPresent() || !types.isEmpty() || !registrations.isEmpty()
				|| date.hasSettings() || time.hasSettings() || timestamp.hasSettings()
				|| number.hasSettings() || booleanValues.hasSettings() || string.hasSettings();
	}

	/** Creates an independent registry for this execution. */
	public Converters createConverters() {
		Converters result = new Converters();
		if (getEnumEmptyToNull().isPresent()) result.setEnumEmptyToNull(getEnumEmptyToNull().get());
		applyGroup(result, date, LocalDate.class, java.sql.Date.class);
		applyGroup(result, time, LocalTime.class, OffsetTime.class, java.sql.Time.class);
		applyGroup(result, timestamp, LocalDateTime.class, OffsetDateTime.class, ZonedDateTime.class,
				Instant.class, java.util.Date.class, java.sql.Timestamp.class, Calendar.class);
		applyGroup(result, number, Byte.class, byte.class, Short.class, short.class, Integer.class, int.class,
				Long.class, long.class, Float.class, float.class, Double.class, double.class, BigInteger.class, BigDecimal.class);
		applyGroup(result, booleanValues, Boolean.class, boolean.class);
		applyGroup(result, string, String.class);
		result.setStringConverter(result.getConverter(String.class));
		types.forEach((name, options) -> {
			Class<?> type = load(name);
			if (!result.getConverterMap().containsKey(type)) {
				throw new GradleException("converters.forType requires a standard registered type: " + name
						+ "; use register or registerFactory for a custom type");
			}
			Converter<?> current = result.getConverter(type);
			if (current instanceof StringConverter text) {
				String mode = text instanceof TrimModeStringConverter trimmed ? trimmed.getTrimMode() : "NONE";
				StringConverter independent = new TrimModeStringConverter(mode);
				independent.setConverters(result);
				independent.setUseIntern(text.isUseIntern());
				result.put(type, independent);
			}
			apply(result, type, options);
		});
		for (ConverterRegistration registration : registrations) {
			try {
				Class<?> implementation = load(registration.getImplementationClass().get());
				Object instance = implementation.getConstructor().newInstance();
				Map<String, String> parameters = registration.getParameters().get();
				Converter<?> converter;
				if (registration.getFactory().get()) {
					converter = ((ConverterFactory) instance).create(result, Collections.unmodifiableMap(parameters));
				} else {
					converter = (Converter<?>) instance;
					if (converter instanceof StringConverter text) text.setConverters(result);
					if (converter instanceof NumberConverter numeric) numeric.setConverters(result);
					for (var entry : parameters.entrySet()) {
						if (entry.getKey().isEmpty()) throw new IllegalArgumentException("Converter property name must not be empty");
						String setterName = "set" + Character.toUpperCase(entry.getKey().charAt(0)) + entry.getKey().substring(1);
						List<Method> setters = Arrays.stream(implementation.getMethods())
								.filter(m -> m.getName().equals(setterName) && m.getParameterCount() == 1).toList();
						if (setters.size() != 1) throw new IllegalArgumentException(
								"Unknown or ambiguous converter property: " + entry.getKey());
						Method setter = setters.getFirst();
						Class<?> parameterType = setter.getParameterTypes()[0];
						if (!(parameterType.isPrimitive() || parameterType == String.class || parameterType.isEnum()
								|| parameterType == Boolean.class || parameterType == Character.class
								|| parameterType == Byte.class || parameterType == Short.class || parameterType == Integer.class
								|| parameterType == Long.class || parameterType == Float.class || parameterType == Double.class
								|| parameterType == BigDecimal.class || parameterType == BigInteger.class)) {
							throw new IllegalArgumentException("Converter property " + entry.getKey() + " requires a factory: " + parameterType.getName());
						}
						setter.invoke(instance, result.convertObject(entry.getValue(), parameterType));
					}
				}
				result.put(load(registration.getTargetType().get()), Objects.requireNonNull(converter, "factory returned null"));
			} catch (Exception e) {
				throw new GradleException("converters registration for " + registration.getTargetType().get()
						+ " using " + registration.getImplementationClass().get() + " failed", e);
			}
		}
		return result;
	}
	private static Class<?> load(String name) {
		return switch (name) {
			case "boolean" -> boolean.class; case "byte" -> byte.class; case "short" -> short.class;
			case "int" -> int.class; case "long" -> long.class; case "float" -> float.class;
			case "double" -> double.class; case "char" -> char.class;
			default -> {
				try { yield Class.forName(name, true, Thread.currentThread().getContextClassLoader()); }
				catch (ClassNotFoundException e) { throw new GradleException("converters class not found: " + name, e); }
			}
		};
	}
	private static void applyGroup(Converters result, ConverterOptions options, Class<?>... types) {
		for (Class<?> type : types) apply(result, type, options);
	}
	@SuppressWarnings({"rawtypes", "unchecked"})
	private static void apply(Converters result, Class<?> type, ConverterOptions options) {
		try {
			Converter converter = result.getConverter(type);
			boolean numeric = converter instanceof AbstractNumberConverter;
			boolean temporal = converter instanceof AbstractJava8DateConverter || converter instanceof AbstractDateConverter;
			boolean bool = converter instanceof BooleanConverter;
			boolean text = converter instanceof StringConverter;
			require(!options.getOutputPattern().isPresent() || numeric || temporal, "outputPattern", type);
			require(options.getInputPatterns().getOrElse(List.of()).isEmpty() || temporal, "inputPatterns", type);
			require(!options.getLocale().isPresent() || numeric || temporal, "locale", type);
			require(!options.getZoneId().isPresent() || temporal, "zoneId", type);
			require(!options.getRoundingMode().isPresent() || numeric, "roundingMode", type);
			require(!(options.getTrueString().isPresent() || options.getFalseString().isPresent()) || bool, "trueString/falseString", type);
			require(!(options.getTrim().isPresent() || options.getUseIntern().isPresent()) || text, "trim/useIntern", type);
			Locale locale = options.getLocale().isPresent() ? new Locale.Builder().setLanguageTag(options.getLocale().get()).build() : null;
			if (numeric && (options.getOutputPattern().isPresent() || locale != null || options.getRoundingMode().isPresent())) {
				AbstractNumberConverter number = (AbstractNumberConverter) converter;
				NumberFormat format = number.getNumberFormat();
				RoundingMode inheritedRounding = format == null ? null : format.getRoundingMode();
				if (options.getOutputPattern().isPresent()) {
					DecimalFormatSymbols symbols = locale != null ? DecimalFormatSymbols.getInstance(locale)
							: format instanceof DecimalFormat decimal ? decimal.getDecimalFormatSymbols()
							: DecimalFormatSymbols.getInstance();
					format = new DecimalFormat(options.getOutputPattern().get(), symbols);
				} else if (locale != null && format instanceof DecimalFormat decimal) {
					format = new DecimalFormat(decimal.toPattern(), DecimalFormatSymbols.getInstance(locale));
				} else if (locale != null || format == null) {
					format = NumberFormat.getNumberInstance(locale != null ? locale : Locale.getDefault());
				} else format = (NumberFormat) format.clone();
				if (inheritedRounding != null) format.setRoundingMode(inheritedRounding);
				if (options.getRoundingMode().isPresent()) format.setRoundingMode(RoundingMode.valueOf(options.getRoundingMode().get()));
				number.setNumberFormat(format);
			}
			if (temporal) {
				AbstractJava8DateConverter date = converter instanceof AbstractDateConverter legacy
						? legacy.getZonedDateTimeConverter() : (AbstractJava8DateConverter) converter;
				// Calendar and ZonedDateTime share a converter by default; isolate legacy overrides.
				if (converter instanceof AbstractDateConverter legacy) {
					date = (AbstractJava8DateConverter) date.clone();
					legacy.setZonedDateTimeConverter((ZonedDateTimeConverter) date);
				}
				if (options.getOutputPattern().isPresent()) {
					DateTimeFormatter previous = date.getFormat();
					DateTimeFormatter output = DateTimeFormatter.ofPattern(options.getOutputPattern().get(),
							previous == null ? Locale.getDefault() : previous.getLocale());
					if (previous != null && previous.getZone() != null) output = output.withZone(previous.getZone());
					date.setFormat(output);
				}
				if (locale != null && date.getFormat() != null) date.setFormat(date.getFormat().withLocale(locale));
				ZoneId zone = options.getZoneId().isPresent() ? ZoneId.of(options.getZoneId().get()) : null;
				if (zone != null && date.getFormat() != null) date.setFormat(date.getFormat().withZone(zone));
				List<String> patterns = options.getInputPatterns().getOrElse(List.of());
				DateTimeFormatter[] formats = patterns.isEmpty() ? date.getParseFormats() : patterns.stream()
						.map(DateTimeFormatter::ofPattern).toArray(DateTimeFormatter[]::new);
				if (formats != null) {
					DateTimeFormatter[] adjusted = formats.clone();
					for (int i = 0; i < adjusted.length; i++) {
						if (locale != null) adjusted[i] = adjusted[i].withLocale(locale);
						if (zone != null) adjusted[i] = adjusted[i].withZone(zone);
					}
					date.setParseFormats(adjusted);
				}
			}
			if (bool) {
				BooleanConverter booleanConverter = (BooleanConverter) converter;
				if (options.getTrueString().isPresent() && options.getFalseString().isPresent()) {
					booleanConverter.setStrings(options.getTrueString().get(), options.getFalseString().get());
				} else if (options.getTrueString().isPresent()) booleanConverter.setTrueString(options.getTrueString().get());
				else if (options.getFalseString().isPresent()) booleanConverter.setFalseString(options.getFalseString().get());
			}
			if (text) {
				if (options.getTrim().isPresent()) {
					StringConverter replacement = new TrimModeStringConverter(options.getTrim().get());
					replacement.setConverters(result);
					replacement.setUseIntern(((StringConverter) converter).isUseIntern());
					result.put(type, replacement);
					converter = replacement;
				}
				if (options.getUseIntern().isPresent()) ((StringConverter) converter).setUseIntern(options.getUseIntern().get());
			}
		} catch (Exception e) {
			throw new GradleException("converters settings for " + type.getName() + " failed: " + e.getMessage(), e);
		}
	}
	private static void require(boolean condition, String property, Class<?> type) {
		if (!condition) throw new IllegalArgumentException(property + " is invalid for " + type.getName());
	}
}
