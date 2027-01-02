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

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataFilter;
import dev.sqlapp.data.db.command.generator.testdata.TestDataProvider;

/**
 * Test data for the United States ({@code en-US}).
 */
public class UsEnglishTestDataProvider extends AbstractTestDataProvider<UsEnglishTestDataProvider.Row> {
	private static final String BASE = "en-US/";

	/** Loaded on first use and shared by all instances. */
	private static final class Data {
		static final Lists ALL = new Lists(TsvResource.read(BASE + "last-names.tsv"),
				TsvResource.read(BASE + "first-names.tsv"), TsvResource.read(BASE + "addresses.tsv"),
				TsvResource.read(BASE + "company-industries.tsv"), TsvResource.weighted(TsvResource.read(BASE + "banks.tsv")),
				TsvResource.read(BASE + "products.tsv"));
		static final List<String[]> STREETS = TsvResource.read(BASE + "streets.tsv");
		static final List<String> BRANDS = TsvResource.read(BASE + "company-words.tsv", "brand");
		static final List<String> LEGAL_FORMS = TsvResource.read(BASE + "company-words.tsv", "legalForm");
		static final List<String> DEPARTMENTS = TsvResource.read(BASE + "jobs.tsv", "department");
		/** part, text, minimum age, weight */
		static final List<String[]> JOB_TITLES = TsvResource.weighted(TsvResource.read(BASE + "jobs.tsv").stream()
				.filter(r -> r[0].equals("jobTitle")).toList());
	}

	private record Lists(List<String[]> lastNames, List<String[]> firstNames, List<String[]> addresses,
			List<String[]> industries, List<String[]> banks, List<String[]> products) {
		Lists filter(final TestDataFilter filter) {
			return new Lists(filter.apply(lastNames, LAST_NAME_FIELDS), filter.apply(firstNames, FIRST_NAME_FIELDS),
					filter.apply(addresses, ADDRESS_FIELDS), filter.apply(industries, INDUSTRY_FIELDS),
					filter.apply(banks, BANK_FIELDS), filter.apply(products, PRODUCT_FIELDS));
		}
	}

	private static final Map<String, Function<String[], String>> LAST_NAME_FIELDS = Map.of("person.lastName",
			TsvResource.column(0));
	private static final Map<String, Function<String[], String>> FIRST_NAME_FIELDS = Map.of("person.firstName",
			TsvResource.column(0), "person.gender", TsvResource.column(1));
	private static final Map<String, Function<String[], String>> ADDRESS_FIELDS = Map.of("address.postalCode", TsvResource.column(0),
			"address.regionCode", TsvResource.column(1),
			"address.region", TsvResource.column(2),
			"address.city", TsvResource.column(3));

	private static final Map<String, Function<String[], String>> INDUSTRY_FIELDS = Map.of("company.industryCode",
			TsvResource.column(0), "company.industry", TsvResource.column(1));

	private static final Map<String, Function<String[], String>> BANK_FIELDS = Map.of("bank.name", TsvResource.column(0));
	private static final Map<String, Function<String[], String>> PRODUCT_FIELDS = Map.of("product.category",
			TsvResource.column(0), "product.name", TsvResource.column(1));

	/** Null until the first row, so that suggesting generators does not load the data. */
	private volatile Lists lists;

	public UsEnglishTestDataProvider() {
		this(null);
	}

	private UsEnglishTestDataProvider(final TestDataFilter filter) {
		super(Locale.US, filter);
		if (filter != null) {
			this.lists = Data.ALL.filter(filter);
		}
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
		define("company.name", Row::company, 41);
		define("company.department", Row::department, 24);
		define("person.jobTitle", r -> r.jobTitle(Data.JOB_TITLES), 23);
		define("address.building", Row::building, 9);
		define("address.latitude", r -> new BigDecimal(r.address[5]), 8);
		define("address.longitude", r -> new BigDecimal(r.address[6]), 9);
		define("bank.name", r -> r.bank[0], 65);
		define("bank.routingNumber", Row::routingNumber, 9);
		define("bank.accountType", Row::accountType, 8);
		define("bank.accountNumber", r -> AbstractRow.randomDigits(r.context.random("bankAccount"), 10), 10);
		define("bank.accountHolder", r -> r.firstName[0] + " " + r.lastName, 24);
		define("product.category", r -> r.product[0], 17);
		define("product.name", r -> r.product[1], 33);
		define("product.price", r -> new BigDecimal(r.product[2]), 6);
		define("product.upcCode", r -> r.product[3], 12);
		define("company.industry", r -> r.industry[1], 72);
		define("company.industryCode", r -> r.industry[0], 5);
	}

	@Override
	protected Row newRow(final TestDataContext context) {
		if (lists == null) {
			lists = Data.ALL;
		}
		return new Row(context, common, lists);
	}

	@Override
	protected Set<String> getLocaleFilterNames() {
		final Set<String> names = new TreeSet<>(ADDRESS_FIELDS.keySet());
		names.addAll(LAST_NAME_FIELDS.keySet());
		names.addAll(FIRST_NAME_FIELDS.keySet());
		names.addAll(INDUSTRY_FIELDS.keySet());
		names.addAll(BANK_FIELDS.keySet());
		names.addAll(PRODUCT_FIELDS.keySet());
		return names;
	}

	@Override
	public TestDataProvider filter(final TestDataFilter filter) {
		return new UsEnglishTestDataProvider(filter);
	}

	static final class Row extends AbstractRow {
		private static final int[] ROUTING_WEIGHTS = { 3, 7, 1 };
		private final String lastName;
		/** name, gender */
		private final String[] firstName;
		/** postalCode, regionCode, region, city, areaCode, latitude, longitude */
		private final String[] address;
		/** code, industry, word in the company name */
		private final String[] industry;
		/** name, weight */
		private final String[] bank;
		/** category, name, price, code */
		private final String[] product;

		private Row(final TestDataContext context, final Common common, final Lists lists) {
			super(context, common);
			final Random person = context.random("person");
			this.lastName = TsvResource.pick(lists.lastNames(), person)[0];
			this.firstName = TsvResource.pick(lists.firstNames(), person);
			this.address = TsvResource.pick(lists.addresses(), context.random("address"));
			this.industry = TsvResource.pick(lists.industries(), context.random("industry"));
			this.bank = TsvResource.pick(lists.banks(), context.random("bank"));
			this.product = TsvResource.pick(lists.products(), context.random("product"));
		}

		@Override
		protected String asciiName() {
			return letters(firstName[0]) + "." + letters(lastName);
		}

		private String accountType() {
			return context.random("accountType").nextInt(10) < 6 ? "Checking" : "Savings";
		}

		/**
		 * The check digit is valid, but no routing number starts with 99, so the number
		 * belongs to no bank.
		 */
		private String routingNumber() {
			final String body = "99" + randomDigits(context.random("routingNumber"), 6);
			int sum = 0;
			for (int i = 0; i < body.length(); i++) {
				sum += (body.charAt(i) - '0') * ROUTING_WEIGHTS[i % 3];
			}
			return body + (10 - sum % 10) % 10;
		}

		private String department() {
			return TsvResource.pick(Data.DEPARTMENTS, context.random("department"));
		}

		private String building() {
			final Random random = context.random("building");
			return TsvResource.pick(List.of("Apt", "Apt", "Unit", "Suite"), random) + " " + (random.nextInt(9) + 1) + "0"
					+ (random.nextInt(9) + 1);
		}

		@Override
		protected String cardHolder() {
			return (firstName[0] + " " + lastName).toUpperCase(Locale.ROOT);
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
			return TsvResource.pick(Data.BRANDS, random) + " " + industry[2] + " "
					+ TsvResource.pick(Data.LEGAL_FORMS, random);
		}
	}
}
