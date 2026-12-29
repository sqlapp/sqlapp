/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.gradle.testfixtures.ProjectBuilder
import dev.sqlapp.gradle.plugins.extension.ConvertersExtension
import dev.sqlapp.data.converter.*
import java.time.*

class ConvertersExtensionTest {
	private ConvertersExtension settings() {
		ProjectBuilder.builder().build().objects.newInstance(ConvertersExtension)
	}
	@Test void defaultsAreLazyAndIndependent() {
		def options = settings()
		assertFalse(options.hasSettings())
		def first = options.createConverters()
		first.getConverter(Boolean).setTrueString('yes')
		assertEquals('1', options.createConverters().convertString(true))
	}
	@Test void appliesFormatsAndTypeOverrides() {
		def options = settings()
		options.number { outputPattern.set('000.00'); locale.set('en-US'); roundingMode.set('HALF_UP') }
		options.forType(BigDecimal) { outputPattern.set('0.0') }
		options.booleanValues { trueString.set('true') }
		options.date { outputPattern.set('uuuu/MM/dd'); inputPatterns.set(['dd-MM-uuuu']) }
		options.timestamp { outputPattern.set('uuuu/MM/dd HH:mm') }
		options.forType(java.sql.Timestamp) { outputPattern.set('HH:mm') }
		options.string { trim.set('BOTH'); useIntern.set(true) }
		def registry = options.createConverters()
		assertEquals('012.00', registry.convertString(12))
		assertEquals('12.3', registry.convertString(new BigDecimal('12.25')))
		assertEquals('true', registry.convertString(true))
		assertEquals('false', registry.convertString(false))
		assertEquals('2026/12/29', registry.convertString(LocalDate.of(2026, 12, 29)))
		assertEquals(LocalDate.of(2026, 12, 29), registry.convertObject('29-12-2026', LocalDate))
		assertEquals('2026/12/29 12:34', registry.convertString(LocalDateTime.of(2026, 12, 29, 12, 34)))
		assertEquals('12:34', registry.convertString(java.sql.Timestamp.valueOf('2026-12-29 12:34:00')))
		assertEquals('value', registry.convertString(' \tvalue\n'))
		assertSame('value'.intern(), registry.convertObject(new String(' value '), String))
		assertEquals('', registry.convertString('   '))
		assertEquals('value', registry.convertString(new String[] {' value '}[0]))
	}
    @Test void typeOverridesRetainCategoryLocaleZoneAndRounding() {
        def options = settings()
        options.number { locale.set('de-DE'); outputPattern.set('0.00'); roundingMode.set('HALF_UP') }
        options.forType(BigDecimal) { outputPattern.set('0.0') }
        options.timestamp { locale.set('fr-FR'); zoneId.set('UTC'); outputPattern.set('uuuu-MM-dd') }
        options.forType(Instant) { outputPattern.set('MMM') }
        def registry = options.createConverters()
        assertEquals('12,3', registry.convertString(new BigDecimal('12.25')))
        def instant = registry.getConverter(Instant)
        assertEquals(Locale.forLanguageTag('fr-FR'), instant.format.locale)
        assertEquals(ZoneId.of('UTC'), instant.format.zone)
    }

    @Test void exactStringOverrideDoesNotChangeClobAlias() {
        def options = settings()
        options.string { trim.set('BOTH') }
        options.forType(String) { trim.set('END') }
        def registry = options.createConverters()
        assertEquals('  value', registry.convertString('  value  '))
        assertEquals('value', registry.convertString('  value  ', java.sql.Clob))
    }

	@Test void validatesSettingsAndRegistrations() {
		def options = settings()
		options.string { trim.set('invalid') }
		assertTrue(assertThrows(org.gradle.api.GradleException, { options.createConverters() }).message.contains('trim'))
		options = settings()
		options.forType(String) { outputPattern.set('000') }
		assertThrows(org.gradle.api.GradleException, { options.createConverters() })
		options = settings()
        options.forType(Object) { trim.set('BOTH') }
        assertTrue(assertThrows(org.gradle.api.GradleException, { options.createConverters() }).message.contains('standard registered type'))
        options = settings()
		options.register(String, StringConverter, [unknown: 'x'])
		assertThrows(org.gradle.api.GradleException, { options.createConverters() })
		assertThrows(IllegalArgumentException, { options.register(String, StringConverter) })
	}
}
