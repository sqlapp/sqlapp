/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-testdata.
 *
 * sqlapp-testdata is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-testdata is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-testdata.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.testdata;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Random;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;

/**
 * Values that do not depend on the locale.
 */
abstract class AbstractRow {
	/** Domains reserved for documentation by RFC 2606; mail to them reaches nobody. */
	private static final List<String> DOMAINS = List.of("example.com", "example.net", "example.org");
	private static final List<String> NETWORKS = List.of("192.0.2.", "198.51.100.", "203.0.113.");
	private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("MM/yy");
	private static final int MAX_EXPIRY_MONTHS = 60;
	private static final int SUFFIX_LENGTH = 6;
	private static final long SUFFIX_BOUND = 2_176_782_336L; // 36^6

	record Card(String brand, String number) {
	}

	/** Numbers that payment services publish for tests. They cannot be charged. */
	static final List<Card> TEST_CARDS = List.of(new Card("VISA", "4111111111111111"),
			new Card("VISA", "4242424242424242"), new Card("MASTERCARD", "5555555555554444"),
			new Card("MASTERCARD", "5105105105105100"), new Card("AMEX", "378282246310005"),
			new Card("AMEX", "371449635398431"), new Card("DISCOVER", "6011111111111117"),
			new Card("DISCOVER", "6011000990139424"), new Card("DINERS", "30569309025904"),
			new Card("JCB", "3530111333300000"), new Card("JCB", "3566002020360505"));

	/** Data that does not depend on the locale. */
	record Common(List<Card> cards, List<Integer> ages) {
	}

	protected final TestDataContext context;
	private final Common common;

	protected AbstractRow(final TestDataContext context, final Common common) {
		this.context = context;
		this.common = common;
	}

	/** First and last name in lower-case ASCII letters, such as {@code taro.sato}. */
	protected abstract String asciiName();

	/** Name of the person as it is printed on a card, such as {@code TARO SATO}. */
	protected abstract String cardHolder();

	/** The suffix keeps user names and addresses unique within a run. */
	String userName() {
		final String suffix = Long.toString(context.uniqueNumber("userName", SUFFIX_BOUND), 36);
		return asciiName() + "." + "0".repeat(SUFFIX_LENGTH - suffix.length()) + suffix;
	}

	String email() {
		return userName() + "@" + TsvResource.pick(DOMAINS, context.random("domain"));
	}

	/** Age in full years on the base date. */
	int age() {
		return TsvResource.pick(common.ages(), context.random("age"));
	}

	/** @param titles part, text, minimum age, weight; repeated by weight */
	String jobTitle(final List<String[]> titles) {
		final int age = age();
		return TsvResource.pick(titles.stream().filter(title -> Integer.parseInt(title[2]) <= age).toList(),
				context.random("jobTitle"))[1];
	}

	LocalDate birthDate() {
		// The birthdays of everyone with this age on the base date.
		final LocalDate first = context.baseDate().minusYears(age() + 1L).plusDays(1);
		final LocalDate last = context.baseDate().minusYears(age());
		return first.plusDays(context.random("birthDate").nextInt((int) ChronoUnit.DAYS.between(first, last) + 1));
	}

	/** A page on a reserved domain. */
	String url() {
		final Random random = context.random("url");
		return "https://www." + TsvResource.pick(DOMAINS, random) + "/" + randomDigits(random, 8);
	}

	/** An address of the three networks that RFC 5737 reserves for documentation. */
	String ipAddress() {
		final Random random = context.random("ipAddress");
		return TsvResource.pick(NETWORKS, random) + (random.nextInt(254) + 1);
	}

	private Card card() {
		return TsvResource.pick(common.cards(), context.random("card"));
	}

	String cardBrand() {
		return card().brand();
	}

	String cardNumber() {
		return card().number();
	}

	String cardLast4() {
		final String number = cardNumber();
		return number.substring(number.length() - 4);
	}

	String maskedCardNumber() {
		return "*".repeat(cardNumber().length() - 4) + cardLast4();
	}

	/** One month to five years after the base date, so that the card is valid. */
	String cardExpiry() {
		return context.baseDate().plusMonths(1L + context.random("cardExpiry").nextInt(MAX_EXPIRY_MONTHS))
				.format(EXPIRY);
	}

	/**
	 * A unique 16-digit number with a valid check digit. 9999 is no issuer prefix
	 * of a card brand, so it passes a check digit test but not a brand test.
	 */
	String syntheticCardNumber() {
		final String body = "9999" + digits(context.uniqueNumber("card", 100_000_000_000L), 11);
		return body + luhnCheckDigit(body);
	}

	static int luhnCheckDigit(final String body) {
		int sum = 0;
		for (int i = 0; i < body.length(); i++) {
			int digit = body.charAt(body.length() - 1 - i) - '0';
			if (i % 2 == 0) {
				digit *= 2;
				if (digit > 9) {
					digit -= 9;
				}
			}
			sum += digit;
		}
		return (10 - sum % 10) % 10;
	}

	static String digits(final long value, final int length) {
		final String text = Long.toString(value);
		return "0".repeat(length - text.length()) + text;
	}

	static String randomDigits(final Random random, final int length) {
		final StringBuilder builder = new StringBuilder(length);
		for (int i = 0; i < length; i++) {
			builder.append((char) ('0' + random.nextInt(10)));
		}
		return builder.toString();
	}
}
