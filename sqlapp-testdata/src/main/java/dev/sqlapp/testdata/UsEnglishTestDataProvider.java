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
 * Test data for the United States ({@code en-US}).
 */
public class UsEnglishTestDataProvider extends AbstractTestDataProvider<UsEnglishTestDataProvider.Row> {
	private static final String BASE = "en-US/";

	/** Loaded on first use and shared by all instances. */
	private static final class Data {
		static final List<String[]> LAST_NAMES = TsvResource.read(BASE + "last-names.tsv");
		static final List<String[]> FIRST_NAMES = TsvResource.read(BASE + "first-names.tsv");
		static final List<String[]> ADDRESSES = TsvResource.read(BASE + "addresses.tsv");
		static final List<String[]> STREETS = TsvResource.read(BASE + "streets.tsv");
		static final List<String> COMPANY_NAMES = TsvResource.read(BASE + "company-words.tsv", "name");
		static final List<String> BUSINESSES = TsvResource.read(BASE + "company-words.tsv", "business");
		static final List<String> SUFFIXES = TsvResource.read(BASE + "company-words.tsv", "suffix");
	}

	public UsEnglishTestDataProvider() {
		super(Locale.US);
		define("person.fullName", r -> r.firstName[0] + " " + r.lastName, 24);
		define("person.lastName", r -> r.lastName, 12);
		define("person.firstName", r -> r.firstName[0], 12);
		define("person.gender", r -> r.firstName[1], 6);
		define("phone.number", r -> r.phone("-"), 12);
		define("phone.digits", r -> r.phone(""), 10);
		define("address.postalCode", r -> r.address[0], 5);
		define("address.regionCode", r -> r.address[1], 2);
		define("address.region", r -> r.address[2], 20);
		define("address.city", r -> r.address[3], 20);
		define("address.street", Row::street, 25);
		define("address.full",
				r -> r.street() + ", " + r.address[3] + ", " + r.address[1] + " " + r.address[0], 60);
		define("address.countryCode", r -> "US", 2);
		define("company.name", Row::company, 35);
	}

	@Override
	protected Row newRow(final TestDataContext context) {
		return new Row(context);
	}

	static final class Row extends AbstractRow {
		private final String lastName;
		/** name, gender */
		private final String[] firstName;
		/** postalCode, regionCode, region, city, areaCode */
		private final String[] address;

		private Row(final TestDataContext context) {
			super(context);
			final Random person = context.random("person");
			this.lastName = TsvResource.pick(Data.LAST_NAMES, person)[0];
			this.firstName = TsvResource.pick(Data.FIRST_NAMES, person);
			this.address = TsvResource.pick(Data.ADDRESSES, context.random("address"));
		}

		@Override
		protected String asciiName() {
			return letters(firstName[0]) + "." + letters(lastName);
		}

		/** Removes the apostrophe of O'Brien and the space of De Leon. */
		private static String letters(final String name) {
			return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
		}

		private String street() {
			final Random random = context.random("street");
			return (random.nextInt(9899) + 100) + " " + TsvResource.pick(Data.STREETS, random)[0];
		}

		/** 555-0100 to 555-0199 are reserved for fictional use. */
		private String phone(final String separator) {
			return address[4] + separator + "555" + separator + "01" + randomDigits(context.random("phone"), 2);
		}

		private String company() {
			final Random random = context.random("company");
			return TsvResource.pick(Data.COMPANY_NAMES, random) + " " + TsvResource.pick(Data.BUSINESSES, random) + " "
					+ TsvResource.pick(Data.SUFFIXES, random);
		}
	}
}
