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

package dev.sqlapp.util;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

public class PropertyUtils {

	/**
	 * 指定したプロパティのキーを取得します
	 * 
	 * @param clazz
	 * @param propertyFileName
	 * @param key
	 * @param locale
	 */
	public static <T extends Enum<T>> String getPropertyValue(Class<?> clazz, String propertyFileName, String key,
			Locale locale) {
		Properties properties;
		try {
			properties = getProperty(clazz, propertyFileName, locale);
			String value = properties.getProperty(key);
			if (value == null) {
				properties = getProperty(clazz, propertyFileName, null);
				value = properties.getProperty(key);
			}
			return value;
		} catch (FileNotFoundException e) {
			throw new RuntimeException(e);
		}
	}

	private record PropertyCacheKey(Class<?> clazz, String name, Locale locale) {
	}

	private static final Map<PropertyCacheKey, Properties> PROPERTIES_CACHE = new ConcurrentHashMap<>();

	private static Properties getProperty(Class<?> clazz, String name, Locale locale) throws FileNotFoundException {
		final PropertyCacheKey cacheKey = new PropertyCacheKey(clazz, name, locale);
		Properties properties = PROPERTIES_CACHE.get(cacheKey);
		if (properties != null) {
			return properties;
		}
		InputStream in = getInputStream(clazz, name, locale);
		if (in == null) {
			throw new FileNotFoundException(getPropertyPath(clazz, name));
		}
		try {
			properties = new Properties();
			properties.load(in);
			final Properties existing = PROPERTIES_CACHE.putIfAbsent(cacheKey, properties);
			return existing != null ? existing : properties;
		} catch (IOException e) {
			return null;
		} finally {
			FileUtils.close(in);
		}
	}

	private static InputStream getInputStream(Class<?> clazz, String name, Locale locale) {
		InputStream stream = null;
		if (locale != null) {
			stream = FileUtils.getInputStream(clazz, name + "_" + locale.toString() + ".properties");
			if (stream != null) {
				return stream;
			}
			stream = FileUtils.getInputStream(clazz, name + "_" + locale.getLanguage() + ".properties");
			if (stream != null) {
				return stream;
			}
		}
		return FileUtils.getInputStream(clazz, name + ".properties");
	}

	private static String getPropertyPath(Class<?> clazz, String name) {
		String result = "/" + clazz.getPackage().getName().replace(".", "/") + "/" + name + ".properties";
		return result;
	}

	public static String[] convertArray(String[] args) {
		if (args == null) {
			return args;
		}
		if (args.length == 1 && args[0] == null) {
			return null;
		}
		return args;
	}

	public static File[] convertArray(File[] args) {
		if (args == null) {
			return args;
		}
		if (args.length == 1 && args[0] == null) {
			return null;
		}
		return args;
	}
}
