/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.diagnostics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Builds the input of a SHA-256 fingerprint from fields in a fixed order. Each
 * value is written as {@code length:value;} and the UTF-8 bytes are hashed; the
 * result is {@code sha256:} followed by lower-case hex.
 * <p>
 * Every value is prefixed with a type tag, so {@code null} differs from the
 * string {@code "null"}, a number from its text and a list from its elements.
 * Lengths count UTF-16 units. Lists and maps are written as their size followed
 * by their elements. Do not change the encoding: stored fingerprints depend on
 * it; change the artifact's format version instead.
 * </p>
 * A fingerprint is not a signature. It is compared with an expected value kept
 * elsewhere.
 */
public final class FingerprintBuilder {
	private final StringBuilder value = new StringBuilder();

	/** Appends {@code null} with the typed encoding. */
	public FingerprintBuilder addNull() {
		value.append("N;");
		return this;
	}

	/** Appends a string, or {@code null}, with the typed encoding. */
	public FingerprintBuilder add(final String text) {
		if (text == null) {
			return addNull();
		}
		value.append('S').append(text.length()).append(':').append(text).append(';');
		return this;
	}

	/** Appends a number, or {@code null}, with the typed encoding. */
	public FingerprintBuilder add(final Long number) {
		if (number == null) {
			return addNull();
		}
		final String text = number.toString();
		value.append('I').append(text.length()).append(':').append(text).append(';');
		return this;
	}

	/** Appends a boolean, or {@code null}, with the typed encoding. */
	public FingerprintBuilder add(final Boolean bool) {
		if (bool == null) {
			return addNull();
		}
		value.append(bool ? "B1;" : "B0;");
		return this;
	}

	/** Starts a list of {@code size} elements; the elements follow. */
	public FingerprintBuilder startList(final int size) {
		value.append('L').append(size).append(';');
		return this;
	}

	/**
	 * Starts a map of {@code size} entries; the keys and values follow in order.
	 */
	public FingerprintBuilder startMap(final int size) {
		value.append('M').append(size).append(';');
		return this;
	}

	/**
	 * @return {@code sha256:} and the lower-case hex digest of the encoded value
	 */
	public String sha256() {
		return sha256(value.toString().getBytes(StandardCharsets.UTF_8));
	}

	/** @return {@code sha256:} and the lower-case hex digest of the bytes */
	public static String sha256(final byte[] bytes) {
		try {
			return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public String toString() {
		return value.toString();
	}
}
