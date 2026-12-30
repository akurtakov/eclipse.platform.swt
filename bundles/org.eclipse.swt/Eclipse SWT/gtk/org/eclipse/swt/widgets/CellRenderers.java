/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Lars Vogel - initial API and implementation
 *******************************************************************************/
package org.eclipse.swt.widgets;

import org.eclipse.swt.graphics.*;
import org.eclipse.swt.internal.gtk.*;

/**
 * Cell renderer and cell position lookups shared by the GtkTreeView based Table, Tree and List.
 */
final class CellRenderers {

private CellRenderers () {
}

/**
 * Returns the position of the origin of the rows, which GtkTreeView counts from, in the
 * coordinates of the control. On GTK4 these start at the header and do not scroll. On
 * GTK3 the control uses the window of the rows, so both are the same.
 */
static Point getRowsOrigin (long treeView) {
	if (!GTK.GTK4) return new Point (0, 0);
	int [] x = new int [1], y = new int [1];
	GTK.gtk_tree_view_convert_bin_window_to_widget_coords (treeView, 0, 0, x, y);
	return new Point (x [0], y [0]);
}

/** Gets the area of a cell in the coordinates of the control. */
static void getCellArea (long treeView, long path, long column, GdkRectangle rect) {
	GTK.gtk_tree_view_get_cell_area (treeView, path, column, rect);
	/* GTK has already applied the horizontal scroll position */
	rect.y += getRowsOrigin (treeView).y;
}

static long getPixbufRenderer (long column) {
	long list = GTK.gtk_cell_layout_get_cells(column);
	if (list == 0) return 0;
	long originalList = list;
	long pixbufRenderer = 0;
	while (list != 0) {
		long renderer = OS.g_list_data (list);
		if (GTK.GTK_IS_CELL_RENDERER_PIXBUF (renderer)) {
			pixbufRenderer = renderer;
			break;
		}
		list = OS.g_list_next (list);
	}
	OS.g_list_free (originalList);
	return pixbufRenderer;
}

static long getTextRenderer (long column) {
	long list = GTK.gtk_cell_layout_get_cells(column);
	if (list == 0) return 0;
	long originalList = list;
	long textRenderer = 0;
	while (list != 0) {
		long renderer = OS.g_list_data (list);
		if (GTK.GTK_IS_CELL_RENDERER_TEXT (renderer)) {
			textRenderer = renderer;
			break;
		}
		list = OS.g_list_next (list);
	}
	OS.g_list_free (originalList);
	return textRenderer;
}
}
