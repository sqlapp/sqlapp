/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.util.List;

import org.junit.jupiter.api.Test;

class ApplicationIconTest {
	@Test
	void everySizeIsASquareWithTransparentCornersAndAnOpaqueCenter() {
		final var images = ApplicationIcon.images().stream().map(BufferedImage.class::cast).toList();
		assertEquals(List.of(16, 24, 32, 48, 64, 128, 256), images.stream().map(BufferedImage::getWidth).toList());
		for (final var image : images) {
			assertEquals(image.getWidth(), image.getHeight());
			assertTrue(image.getRGB(0, 0) >>> 24 < 128, "corner " + image.getWidth());
			assertEquals(255, image.getRGB(image.getWidth() / 2, image.getHeight() / 2) >>> 24);
		}
	}
}
