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

import java.util.List;
import java.util.Locale;
import java.util.Random;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;

/**
 * Test data for Japan ({@code ja-JP}).
 */
public class JapaneseTestDataProvider extends AbstractTestDataProvider<JapaneseTestDataProvider.Row> {
	private static final String BASE = "ja-JP/";

	/** Loaded on first use and shared by all instances. */
	private static final class Data {
		static final List<String[]> LAST_NAMES = TsvResource.read(BASE + "last-names.tsv");
		static final List<String[]> FIRST_NAMES = TsvResource.read(BASE + "first-names.tsv");
		static final List<String[]> ADDRESSES = TsvResource.read(BASE + "addresses.tsv");
		static final List<String> BRANDS = TsvResource.read(BASE + "company-words.tsv", "brand");
		static final List<String> INDUSTRIES = TsvResource.read(BASE + "company-words.tsv", "industry");
		static final List<String> LEGAL_FORMS = TsvResource.read(BASE + "company-words.tsv", "legalForm");
	}

	public JapaneseTestDataProvider() {
		super(Locale.JAPAN);
		define("person.fullName", r -> r.lastName[0] + " " + r.firstName[0], 8);
		define("person.lastName", r -> r.lastName[0], 4);
		define("person.firstName", r -> r.firstName[0], 4);
		define("person.fullNameKana", r -> r.lastName[1] + " " + r.firstName[1], 12);
		define("person.lastNameKana", r -> r.lastName[1], 6);
		define("person.firstNameKana", r -> r.firstName[1], 6);
		define("person.fullNameRoman", r -> capitalize(r.firstName[2]) + " " + capitalize(r.lastName[2]), 24);
		define("person.gender", r -> r.firstName[3], 6);
		define("phone.number", r -> r.phone("-"), 12);
		define("phone.digits", r -> r.phone(""), 10);
		define("phone.mobile", r -> r.mobile("-"), 13);
		define("phone.mobileDigits", r -> r.mobile(""), 11);
		define("address.postalCode", r -> r.address[0], 8);
		define("address.postalCodeDigits", r -> r.address[0].replace("-", ""), 7);
		define("address.regionCode", r -> r.address[1], 2);
		define("address.region", r -> r.address[2], 4);
		define("address.city", r -> r.address[3], 10);
		define("address.town", r -> r.address[4], 8);
		define("address.houseNumber", Row::houseNumber, 8);
		define("address.street", r -> r.address[4] + r.houseNumber(), 16);
		define("address.full", r -> r.address[2] + r.address[3] + r.address[4] + r.houseNumber(), 30);
		define("address.countryCode", r -> "JP", 2);
		define("company.name", Row::company, 17);
	}

	@Override
	protected Row newRow(final TestDataContext context) {
		return new Row(context);
	}

	private static String capitalize(final String text) {
		return Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	static final class Row extends AbstractRow {
		/** name, kana, roman */
		private final String[] lastName;
		/** name, kana, roman, gender */
		private final String[] firstName;
		/** postalCode, regionCode, region, city, town, hasChome, areaCode */
		private final String[] address;

		private Row(final TestDataContext context) {
			super(context);
			final Random person = context.random("person");
			this.lastName = TsvResource.pick(Data.LAST_NAMES, person);
			this.firstName = TsvResource.pick(Data.FIRST_NAMES, person);
			this.address = TsvResource.pick(Data.ADDRESSES, context.random("address"));
		}

		@Override
		protected String asciiName() {
			return firstName[2] + "." + lastName[2];
		}

		private String houseNumber() {
			final Random random = context.random("houseNumber");
			if ("1".equals(address[5])) {
				return (random.nextInt(3) + 1) + "-" + (random.nextInt(20) + 1) + "-" + (random.nextInt(15) + 1);
			}
			return (random.nextInt(300) + 1) + "-" + (random.nextInt(9) + 1);
		}

		/**
		 * The local part starts with 0. The Japanese numbering plan assigns no such
		 * number, so it cannot belong to a real person.
		 */
		private String phone(final String separator) {
			final Random random = context.random("phone");
			final String area = address[6];
			return area + separator + "0" + randomDigits(random, 5 - area.length()) + separator
					+ randomDigits(random, 4);
		}

		private String mobile(final String separator) {
			final Random random = context.random("mobile");
			return "0" + (random.nextInt(3) + 7) + "0" + separator + "0" + randomDigits(random, 3) + separator
					+ randomDigits(random, 4);
		}

		private String company() {
			final Random random = context.random("company");
			final String name = TsvResource.pick(Data.BRANDS, random) + TsvResource.pick(Data.INDUSTRIES, random);
			final String legalForm = TsvResource.pick(Data.LEGAL_FORMS, random);
			return random.nextBoolean() ? legalForm + name : name + legalForm;
		}
	}
}
