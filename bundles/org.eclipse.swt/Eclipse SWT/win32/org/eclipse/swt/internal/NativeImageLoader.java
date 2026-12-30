/*******************************************************************************
 * Copyright (c) 2025, 2026 Hannes Wellmann and others.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Hannes Wellmann - initial API and implementation
 *******************************************************************************/
package org.eclipse.swt.internal;

import java.io.*;
import java.util.*;

import org.eclipse.swt.graphics.*;
import org.eclipse.swt.internal.DPIUtil.*;
import org.eclipse.swt.internal.image.*;

public class NativeImageLoader {

	public static List<ElementAtZoom<ImageData>> load(ElementAtZoom<InputStream> streamAtZoom, ImageLoader imageLoader, int targetZoom) {
		return FileFormat.load(streamAtZoom, imageLoader, targetZoom);
	}

	public static ImageData load(InputStream streamAtZoom, ImageLoader imageLoader, int width, int height) {
		return FileFormat.load(streamAtZoom, imageLoader, width, height);
	}

	public static void save(OutputStream stream, int format, ImageLoader imageLoader) {
		FileFormat.save(stream, format, imageLoader);
	}

	/**
	 * @return the SVG rasterizer of the platform, used when no
	 *         {@link SVGRasterizer} service is registered, or <code>null</code>
	 */
	public static SVGRasterizer svgRasterizer() {
		return null;
	}
}
