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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class ColumnNameRulesTest {
	private final JapaneseTestDataProvider japanese = new JapaneseTestDataProvider();
	private final UsEnglishTestDataProvider english = new UsEnglishTestDataProvider();

	private static Column column(final Table table, final String name, final long length) {
		final Column column = new Column(name).setDataType(DataType.VARCHAR).setLength(length);
		table.getColumns().add(column);
		return column;
	}

	private String infer(final String table, final String name, final long length) {
		return japanese.inferGenerator(column(new Table(table), name, length)).orElse("-");
	}

	@ParameterizedTest
	@CsvSource({ "CUSTOMERS,EMAIL,100,internet.email", "ORDERS,contactMailAddress,100,internet.email",
			"ORDERS,EMAIL,10,-", "ORDERS,MAIL_FLAG,100,-", "CUSTOMERS,NAME,50,person.fullName",
			"M_USER,NAME,50,person.fullName", "PRODUCTS,NAME,50,-", "CUSTOMERS,PRODUCT_NAME,50,product.name",
			"CUSTOMERS,NAME_KANA,50,person.fullNameKana", "PRODUCTS,NAME_KANA,50,-",
			"SHOPS,ZIP_CODE,8,address.postalCode", "SHOPS,ZIP_CODE,7,address.postalCodeDigits",
			"SHOPS,PREFECTURE,10,address.region", "SHOPS,PREF_CODE,2,address.regionCode", "ORDERS,STATE,10,-",
			"SHOPS,ADDRESS,200,address.full", "LOGS,IP_ADDRESS,200,internet.ipAddress", "LOGS,MAC_ADDRESS,200,-", "SHOPS,ADDRESS2,50,address.building",
			"店舗,建物名,50,address.building", "商品,JANコード,13,product.janCode", "SHOPS,TEL,11,phone.digits",
			"SHOPS,TEL,20,phone.number", "USERS,MOBILE_PHONE,20,phone.mobile",
			"PAYMENTS,CARD_NO,16,payment.cardNumber", "顧客,氏名,50,person.fullName", "顧客,氏名（カナ）,50,person.fullNameKana",
			"商品,名前,50,-", "顧客マスタ,名前,50,person.fullName", "店舗,配送先郵便番号,8,address.postalCode",
			"店舗,都道府県コード,2,address.regionCode", "店舗,携帯電話番号,20,phone.mobile", "顧客,姓,20,person.lastName",
			"商品,商品名,50,product.name", "顧客,口座番号,7,bank.accountNumber",
			"取引先,支店名,50,-", "SHOPS,BRANCH_NAME,50,-", "SHOPS,BANK_NAME,50,bank.name", "COMPANIES,INDUSTRY,50,company.industry", "COMPANIES,INDUSTRY_CODE,1,company.industryCode",
			"PAYMENTS,MASKED_CARD_NUMBER,16,payment.maskedCardNumber", "PAYMENTS,CARD_LAST4,4,payment.cardLast4",
			"PAYMENTS,CARD_HOLDER_NAME,50,payment.cardHolder", "PAYMENTS,CARD_EXPIRY,5,payment.cardExpiry",
			"決済,カード名義,50,payment.cardHolder", "決済,カード番号下4桁,4,payment.cardLast4",
			"取引先,会社名カナ,50,company.nameKana", "店舗,市区町村（カナ）,50,address.cityKana",
			"EMPLOYEES,JOB_TITLE,50,person.jobTitle", "EMPLOYEES,DEPARTMENT_NAME,50,company.department",
			"社員,役職,20,person.jobTitle", "社員,部署名,20,company.department", "顧客,生年月日,10,person.birthDate",
			"CUSTOMERS,BIRTH_DATE,8,-",
			"取引先,業種,50,company.industry", "取引先,業種コード,1,company.industryCode" })
	void suggestsGeneratorsForClearNames(final String table, final String name, final long length,
			final String expected) {
		assertEquals(expected, infer(table, name, length));
	}

	@Test
	void suggestsOnlyBirthDatesForDateColumns() {
		final Table table = new Table("CUSTOMERS");
		final Column birth = column(table, "BIRTH_DATE", 0).setDataType(DataType.DATE);
		final Column email = column(table, "EMAIL", 0).setDataType(DataType.DATE);
		assertEquals("person.birthDate", japanese.inferGenerator(birth).orElse("-"));
		assertEquals("-", english.inferGenerator(email).orElse("-"));
	}

	@Test
	void suggestsCoordinatesForFractionsAndBranchesOfBanks() {
		final Table table = new Table("SHOPS");
		final Column latitude = column(table, "LATITUDE", 9).setDataType(DataType.DECIMAL).setScale(6);
		final Column longitude = column(table, "LNG", 0).setDataType(DataType.DOUBLE);
		final Column whole = column(table, "LAT", 9).setDataType(DataType.DECIMAL).setScale(0);
		final Column branch = column(table, "BRANCH_NAME", 50);
		column(table, "BANK_CODE", 4);
		assertEquals("address.latitude", japanese.inferGenerator(latitude).orElse("-"));
		assertEquals("address.longitude", english.inferGenerator(longitude).orElse("-"));
		assertEquals("-", english.inferGenerator(whole).orElse("-"));
		assertEquals("bank.branchName", japanese.inferGenerator(branch).orElse("-"));
	}

	@ParameterizedTest
	@CsvSource({ "客户,姓名,50,person.fullName", "客户,手机号,11,phone.mobile", "客户,联系电话,20,phone.number",
			"客户,邮箱地址,100,internet.email", "客户,出生日期,10,person.birthDate", "门店,详细地址,200,address.full",
			"门店,邮编,6,address.postalCode", "门店,区县,50,address.district", "日志,IP地址,50,internet.ipAddress",
			"日志,MAC地址,50,-", "供应商,公司名称,50,company.name", "供应商,开户银行,50,bank.name",
			"SHOPS,PROVINCE,20,address.region", "SHOPS,DISTRICT,20,address.district", "商品,商品名称,50,product.name" })
	void suggestsGeneratorsForChineseNames(final String table, final String name, final long length,
			final String expected) {
		assertEquals(expected, new ChineseTestDataProvider().inferGenerator(column(new Table(table), name, length))
				.orElse("-"));
	}

	@Test
	void suggestsPricesOnlyNextToTheProduct() {
		final Table products = new Table("PRODUCTS");
		final Column whole = column(products, "PRICE", 0).setDataType(DataType.INT);
		final Column exact = column(products, "UNIT_PRICE", 10).setDataType(DataType.DECIMAL).setScale(2);
		final Column small = column(products, "PRODUCT_PRICE", 4).setDataType(DataType.DECIMAL).setScale(0);
		column(products, "PRODUCT_NAME", 50);
		final Column orderPrice = column(new Table("ORDER_LINES"), "PRICE", 0).setDataType(DataType.INT);
		assertEquals("product.price", japanese.inferGenerator(whole).orElse("-"));
		assertEquals("-", english.inferGenerator(whole).orElse("-"));
		assertEquals("product.price", english.inferGenerator(exact).orElse("-"));
		assertEquals("-", japanese.inferGenerator(small).orElse("-"));
		assertEquals("-", japanese.inferGenerator(orderPrice).orElse("-"));
	}

	@Test
	void usesTheLogicalNameWhenThePhysicalNameSaysNothing() {
		final Column column = column(new Table("T001"), "C01", 50);
		column.setDisplayName("郵便番号");
		assertEquals("address.postalCode", japanese.inferGenerator(column).orElse("-"));
	}

	@Test
	void usesTheOtherColumnsOfTheTable() {
		final Table table = new Table("SHOPS");
		final Column address = column(table, "ADDRESS", 200);
		final Column state = column(table, "STATE", 2);
		column(table, "CITY", 50);
		column(table, "ZIP", 10);
		assertEquals("address.street", english.inferGenerator(address).orElse("-"));
		assertEquals("address.regionCode", english.inferGenerator(state).orElse("-"));
	}

	@Test
	void uniqueColumnsGetOnlyUniqueValues() {
		final Table table = new Table("CUSTOMERS");
		final Column email = column(table, "EMAIL", 100);
		final Column name = column(table, "NAME", 100);
		final Column card = column(table, "CARD_NUMBER", 20);
		table.getConstraints().addUniqueConstraint("UK1", email);
		table.getConstraints().addUniqueConstraint("UK2", name);
		table.getConstraints().addUniqueConstraint("UK3", card);
		assertEquals("internet.email", japanese.inferGenerator(email).orElse("-"));
		assertEquals("-", japanese.inferGenerator(name).orElse("-"));
		assertEquals("payment.syntheticCardNumber", japanese.inferGenerator(card).orElse("-"));
	}

	@Test
	void ignoresColumnsThatAreNotText() {
		final Table table = new Table("SHOPS");
		final Column column = new Column("ZIP").setDataType(DataType.INT);
		table.getColumns().add(column);
		assertEquals("-", japanese.inferGenerator(column).orElse("-"));
	}
}
