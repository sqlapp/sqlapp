/* Copyright (C) 2026 Tatsuo Satoh */
package com.sqlapp.data.schemas.rowiterator;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;

import org.apache.parquet.bytes.BytesInput;
import org.apache.parquet.compression.CompressionCodecFactory;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.xerial.snappy.Snappy;

import com.github.luben.zstd.Zstd;

import io.airlift.compress.lz4.Lz4Decompressor;

/**
 * Decompresses Parquet pages without Hadoop. The factory of Parquet creates a
 * Hadoop configuration, which needs many libraries and replaces the XML parser of
 * the application.
 */
final class ParquetDecompressors implements CompressionCodecFactory {

	/** Fills the whole output or fails. */
	@FunctionalInterface
	private interface Codec {
		void decompress(byte[] input, byte[] output) throws IOException;
	}

	@Override
	public BytesInputDecompressor getDecompressor(final CompressionCodecName name) {
		return switch (name) {
		case UNCOMPRESSED -> new Decompressor(name, (input, output) -> {
			requireSize(name, output.length, input.length);
			System.arraycopy(input, 0, output, 0, input.length);
		});
		case SNAPPY -> new Decompressor(name, (input, output) -> {
			// Checked first, because the native code does not know the output size.
			requireSize(name, output.length, Snappy.uncompressedLength(input));
			requireSize(name, output.length, Snappy.uncompress(input, 0, input.length, output, 0));
		});
		case GZIP -> new Decompressor(name, (input, output) -> {
			try (var gzip = new GZIPInputStream(new ByteArrayInputStream(input))) {
				requireSize(name, output.length, gzip.readNBytes(output, 0, output.length));
				if (gzip.read() != -1) {
					throw new IOException("A " + name + " page is larger than its header states");
				}
			}
		});
		case ZSTD -> new Decompressor(name, (input, output) -> {
			final long size = Zstd.decompressByteArray(output, 0, output.length, input, 0, input.length);
			if (Zstd.isError(size)) {
				throw new IOException("Invalid " + name + " page: " + Zstd.getErrorName(size));
			}
			requireSize(name, output.length, size);
		});
		case LZ4_RAW -> new Decompressor(name, (input, output) -> requireSize(name, output.length,
				new Lz4Decompressor().decompress(input, 0, input.length, output, 0, output.length)));
		default -> throw new UnsupportedOperationException("Parquet compression " + name
				+ " is not supported; use UNCOMPRESSED, SNAPPY, GZIP, ZSTD or LZ4_RAW");
		};
	}

	private static void requireSize(final CompressionCodecName name, final long expected, final long actual)
			throws IOException {
		if (expected != actual) {
			throw new IOException("A " + name + " page has " + actual + " bytes, but its header states " + expected);
		}
	}

	@Override
	public BytesInputCompressor getCompressor(final CompressionCodecName name) {
		throw new UnsupportedOperationException("This factory only reads");
	}

	@Override
	public void release() {
		// Nothing is kept between pages.
	}

	private record Decompressor(CompressionCodecName name, Codec codec) implements BytesInputDecompressor {

		@Override
		public BytesInput decompress(final BytesInput bytes, final int decompressedSize) throws IOException {
			return BytesInput.from(decompress(bytes.toByteArray(), decompressedSize));
		}

		@Override
		public void decompress(final ByteBuffer input, final int compressedSize, final ByteBuffer output,
				final int decompressedSize) throws IOException {
			final byte[] bytes = new byte[compressedSize];
			input.get(bytes);
			output.put(decompress(bytes, decompressedSize));
		}

		private byte[] decompress(final byte[] input, final int decompressedSize) throws IOException {
			final byte[] output = new byte[decompressedSize];
			try {
				codec.decompress(input, output);
			} catch (final RuntimeException e) {
				throw new IOException("Invalid " + name + " page: " + e.getMessage(), e);
			}
			return output;
		}

		@Override
		public void release() {
			// Nothing to release.
		}
	}
}
