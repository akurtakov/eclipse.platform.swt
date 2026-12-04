/*******************************************************************************
 * Copyright (c) 2026 Aleksandar Kurtakov and others.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Aleksandar Kurtakov - initial API and implementation
 *******************************************************************************/
package org.eclipse.swt.internal.image;

import static java.lang.foreign.ValueLayout.*;

import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.*;
import java.nio.charset.*;

import org.eclipse.swt.*;
import org.eclipse.swt.graphics.*;
import org.eclipse.swt.internal.*;
import org.eclipse.swt.internal.cairo.*;
import org.eclipse.swt.internal.gtk.*;
import org.eclipse.swt.internal.gtk4.*;

/**
 * An {@link SVGRasterizer} that renders SVG with the GtkSvg paintable of
 * GTK 4.24 and newer. The GtkSvg functions are called through the Foreign
 * Function &amp; Memory API, everything else through the existing JNI bindings.
 * <p>
 * {@code currentColor} is resolved with a user stylesheet setting
 * {@code color} on the root element. GtkSvg ranks user styles above
 * presentation attributes, so a {@code color} attribute on the root
 * {@code <svg>} element is overridden; {@code color} set on any other
 * element, in a {@code style} attribute or in a {@code <style>} element
 * still applies.
 * </p>
 */
public class GtkSVGRasterizer implements SVGRasterizer {

	private static final RGB BLACK = new RGB(0, 0, 0);

	/**
	 * GtkSvg is not thread-safe, it shares values without atomic reference
	 * counting, so rasterizations run one at a time.
	 */
	private static final Object LOCK = new Object();

	/**
	 * GtkSvgFeatures: GTK_SVG_SYSTEM_RESOURCES | GTK_SVG_EXTERNAL_RESOURCES.
	 * Animations and the GTK extensions are off, so the result is the static
	 * SVG.
	 */
	private static final int FEATURES = 1 << 1 | 1 << 2;

	private static final byte[] ERROR_SIGNAL = "error\0".getBytes(StandardCharsets.US_ASCII);

	/** Downcall handles and the "error" signal handler, created on first use. */
	private static final class F {
		static final MethodHandle gtk_is_initialized;
		static final MethodHandle gtk_svg_new;
		static final MethodHandle gtk_svg_set_features;
		static final MethodHandle gtk_svg_set_stylesheet;
		static final MethodHandle gtk_svg_load_from_bytes;
		static final MethodHandle gtk_svg_error_get_element;
		static final MemorySegment errorHandler;

		static {
			Linker linker = Linker.nativeLinker();
			SymbolLookup lookup = loadGtk();
			gtk_is_initialized = downcall(linker, lookup, "gtk_is_initialized", FunctionDescriptor.of(JAVA_INT));
			gtk_svg_new = downcall(linker, lookup, "gtk_svg_new", FunctionDescriptor.of(JAVA_LONG));
			gtk_svg_set_features = downcall(linker, lookup, "gtk_svg_set_features", FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT));
			gtk_svg_set_stylesheet = downcall(linker, lookup, "gtk_svg_set_stylesheet", FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_LONG));
			gtk_svg_load_from_bytes = downcall(linker, lookup, "gtk_svg_load_from_bytes", FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_LONG));
			gtk_svg_error_get_element = downcall(linker, lookup, "gtk_svg_error_get_element", FunctionDescriptor.of(ADDRESS, ADDRESS));
			MemorySegment handler = null;
			try {
				MethodHandle onError = MethodHandles.lookup().findStatic(GtkSVGRasterizer.class, "onError",
						MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class));
				handler = linker.upcallStub(onError, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS), Arena.global());
			} catch (ReflectiveOperationException e) {
				// leave null, isAvailable() reports false
			}
			errorHandler = handler;
		}

		private static SymbolLookup loadGtk() {
			try {
				return SymbolLookup.libraryLookup("libgtk-4.so.1", Arena.global());
			} catch (IllegalArgumentException e) {
				return null;
			}
		}

		private static MethodHandle downcall(Linker linker, SymbolLookup lookup, String name, FunctionDescriptor descriptor) {
			MemorySegment address = lookup == null ? null : lookup.find(name).orElse(null);
			return address == null ? null : linker.downcallHandle(address, descriptor);
		}

		static boolean isLoaded() {
			return gtk_is_initialized != null && gtk_svg_new != null && gtk_svg_set_features != null && gtk_svg_set_stylesheet != null
					&& gtk_svg_load_from_bytes != null && gtk_svg_error_get_element != null && errorHandler != null;
		}
	}

	/**
	 * @return whether GtkSvg can be used: GTK 4.24 or newer is running and the
	 *         GtkSvg functions are found
	 */
	public static boolean isAvailable() {
		if (!GTK.GTK4 || GTK.GTK_VERSION < OS.VERSION(4, 24, 0)) {
			return false;
		}
		try {
			return F.isLoaded();
		} catch (LinkageError | RuntimeException e) {
			// native access denied or library not loadable
			return false;
		}
	}

	/**
	 * The handler of the GtkSvg "error" signal. Sets the int at <code>data</code>
	 * to 1 for an error outside of any element, as reported for broken XML and
	 * for a root element that is not &lt;svg&gt;.
	 */
	@SuppressWarnings("unused")
	private static void onError(MemorySegment svg, MemorySegment error, MemorySegment data) {
		try {
			MemorySegment element = (MemorySegment) F.gtk_svg_error_get_element.invokeExact(error);
			if (element.address() == 0) {
				data.reinterpret(JAVA_INT.byteSize()).set(JAVA_INT, 0, 1);
			}
		} catch (Throwable e) {
			// must not throw back into native code
		}
	}

	@Override
	public ImageData rasterizeSVG(InputStream stream, int zoom) {
		return rasterizeSVG(stream, zoom, BLACK);
	}

	@Override
	public ImageData rasterizeSVG(InputStream stream, int width, int height) {
		return rasterizeSVG(stream, width, height, BLACK);
	}

	@Override
	public ImageData rasterizeSVG(InputStream stream, int zoom, RGB currentColor) {
		if (zoom < 0) {
			SWT.error(SWT.ERROR_INVALID_ARGUMENT);
		}
		return rasterize(stream, zoom, -1, -1, currentColor);
	}

	@Override
	public ImageData rasterizeSVG(InputStream stream, int width, int height, RGB currentColor) {
		if (width <= 0 || height <= 0) {
			SWT.error(SWT.ERROR_INVALID_ARGUMENT);
		}
		return rasterize(stream, -1, width, height, currentColor);
	}

	/**
	 * Rasterizes at <code>zoom</code> if it is not negative, otherwise at
	 * <code>width</code> x <code>height</code>.
	 */
	private ImageData rasterize(InputStream stream, int zoom, int width, int height, RGB currentColor) {
		byte[] data;
		try {
			data = stream.readAllBytes();
		} catch (IOException e) {
			SWT.error(SWT.ERROR_IO, e);
			return null;
		}
		synchronized (LOCK) {
			return rasterize(data, zoom, width, height, currentColor);
		}
	}

	private ImageData rasterize(byte[] data, int zoom, int width, int height, RGB currentColor) {
		long svg = 0, bytes = 0, stylesheet = 0;
		try (Arena arena = Arena.ofConfined()) {
			// GtkSvg crashes before gtk_init(), which creating a Display does
			if ((int) F.gtk_is_initialized.invokeExact() == 0) {
				SWT.error(SWT.ERROR_UNSUPPORTED_FORMAT, null, " [SVG needs a Display]");
			}
			svg = (long) F.gtk_svg_new.invokeExact();
			F.gtk_svg_set_features.invokeExact(svg, FEATURES);
			byte[] css = currentColorStylesheet(currentColor);
			stylesheet = OS.g_bytes_new(css, css.length);
			F.gtk_svg_set_stylesheet.invokeExact(svg, stylesheet);
			MemorySegment failed = arena.allocate(JAVA_INT);
			OS.g_signal_connect(svg, ERROR_SIGNAL, F.errorHandler.address(), failed.address());
			bytes = OS.g_bytes_new(data, data.length);
			F.gtk_svg_load_from_bytes.invokeExact(svg, bytes);
			int intrinsicWidth = GTK4.gdk_paintable_get_intrinsic_width(svg);
			int intrinsicHeight = GTK4.gdk_paintable_get_intrinsic_height(svg);
			if (intrinsicWidth <= 0 || intrinsicHeight <= 0) {
				SWT.error(SWT.ERROR_INVALID_IMAGE);
			}
			if (zoom >= 0) {
				width = Math.round(intrinsicWidth * zoom / 100f);
				height = Math.round(intrinsicHeight * zoom / 100f);
				if (width <= 0 || height <= 0) {
					SWT.error(SWT.ERROR_INVALID_ARGUMENT);
				}
			}
			return render(svg, width, height, failed.get(JAVA_INT, 0) != 0);
		} catch (SWTException | IllegalArgumentException e) {
			throw e;
		} catch (Throwable e) {
			SWT.error(SWT.ERROR_INVALID_IMAGE, e);
			return null;
		} finally {
			if (svg != 0) OS.g_object_unref(svg);
			if (bytes != 0) OS.g_bytes_unref(bytes);
			if (stylesheet != 0) OS.g_bytes_unref(stylesheet);
		}
	}

	/** A user stylesheet that resolves {@code currentColor} at the root to <code>color</code>. */
	private static byte[] currentColorStylesheet(RGB color) {
		return String.format(":root { color: #%02x%02x%02x; }", color.red, color.green, color.blue)
				.getBytes(StandardCharsets.US_ASCII);
	}

	/**
	 * @param failed whether a top-level error was reported while loading; with
	 *               nothing to draw, GtkSvg dropped the content and the SVG is
	 *               invalid
	 */
	private static ImageData render(long svg, int width, int height, boolean failed) {
		long snapshot = GTK4.gtk_snapshot_new();
		GTK4.gdk_paintable_snapshot(svg, snapshot, width, height);
		long node = GTK4.gtk_snapshot_free_to_node(snapshot);
		if (node == 0 && failed) {
			SWT.error(SWT.ERROR_INVALID_IMAGE);
		}
		long surface = Cairo.cairo_image_surface_create(Cairo.CAIRO_FORMAT_ARGB32, width, height);
		try {
			if (surface == 0) {
				SWT.error(SWT.ERROR_NO_HANDLES);
			}
			if (node != 0) {
				long cairo = Cairo.cairo_create(surface);
				GTK4.gsk_render_node_draw(node, cairo);
				Cairo.cairo_destroy(cairo);
			}
			Cairo.cairo_surface_flush(surface);
			return toImageData(surface, width, height);
		} finally {
			if (node != 0) GTK4.gsk_render_node_unref(node);
			if (surface != 0) Cairo.cairo_surface_destroy(surface);
		}
	}

	/** Copies a premultiplied ARGB32 cairo surface into straight-alpha image data. */
	private static ImageData toImageData(long surface, int width, int height) {
		long pixels = Cairo.cairo_image_surface_get_data(surface);
		int stride = Cairo.cairo_image_surface_get_stride(surface);
		int oa, or, og, ob;
		if (OS.BIG_ENDIAN) {
			oa = 0; or = 1; og = 2; ob = 3;
		} else {
			oa = 3; or = 2; og = 1; ob = 0;
		}
		ImageData imageData = new ImageData(width, height, 24, new PaletteData(0xFF0000, 0xFF00, 0xFF));
		byte[] data = imageData.data;
		byte[] alphaData = new byte[width * height];
		byte[] line = new byte[stride];
		for (int y = 0; y < height; y++) {
			C.memmove(line, pixels + (long) y * stride, stride);
			int dataOffset = y * imageData.bytesPerLine;
			for (int x = 0, offset = 0; x < width; x++, offset += 4) {
				int a = line[offset + oa] & 0xFF;
				alphaData[y * width + x] = (byte) a;
				if (a == 0) {
					dataOffset += 3;
					continue;
				}
				data[dataOffset++] = unpremultiply(line[offset + or], a);
				data[dataOffset++] = unpremultiply(line[offset + og], a);
				data[dataOffset++] = unpremultiply(line[offset + ob], a);
			}
		}
		imageData.alphaData = alphaData;
		return imageData;
	}

	private static byte unpremultiply(byte color, int alpha) {
		int c = color & 0xFF;
		return (byte) (alpha == 0xFF ? c : Math.min(0xFF, (c * 0xFF + alpha / 2) / alpha));
	}
}
