package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The dock band's corners are concentric with its tiles' corners. */
public class DockCornersTest {
    private static final float DENSITY = 2f;   // 1080p TV, 320 dpi
    /** activity_main.xml: 56dp root padding and 10dp grid padding on each side of a 1920 px screen. */
    private static final int INNER = 1920 - 2 * 56 * 2 - 2 * 10 * 2;

    @Test public void bandRadiusIsTileRadiusPlusPaddingUpToTwiceTheRadius() {
        assertEquals(50f, DockDecoration.radiusPx(25f, 52f), 0f);
        assertEquals(40f, DockDecoration.radiusPx(25f, 15f), 0f);
    }

    @Test public void bandRadiusFollowsTheFocusedTileNotTheRestingOne() {
        // 250 x 152 tile, radius 40, zoom 1.26, even padding 45 at the sides and 37 above and below.
        float radius = DockDecoration.focusedRadiusPx(40f, 1.26f, 250, 152, 45f, 37f);
        float focused = 40f * 1.26f;
        assertTrue("larger than the focused corners", radius > focused);
        assertTrue("smaller than the old radius from the resting tile", radius < DockDecoration.radiusPx(40f, 45f));
        // the gap between the zoomed tile and the band's edge is the smaller of 45-32.5 and 37-19.76
        assertEquals(focused + 12.5f, radius, 0.01f);
    }

    @Test public void squareTilesGiveASquareBandWhateverThePadding() {
        assertEquals(0f, DockDecoration.focusedRadiusPx(0f, 1.26f, 250, 152, 45f, 37f), 0f);
    }

    @Test public void evenPaddingIsTheGapBetweenTilesUnlessTheEdgeIsTighter() {
        assertEquals(50f, DockDecoration.evenPaddingPx(1000, 4, 200, 80f), 0.001f);
        assertEquals(30f, DockDecoration.evenPaddingPx(1000, 4, 200, 30f), 0.001f);
        assertEquals(0f, DockDecoration.evenPaddingPx(1000, 0, 200, 30f), 0.001f);
    }

    @Test public void evenPaddingStaysPositiveAndBelowTheCellFromFourToSevenColumns() {
        for (int columns = 4; columns <= 7; columns++) {
            int tile = AppAdapter.tileWidthPx(INNER, columns, DENSITY);
            float gap = INNER / (float) columns - tile;
            float pad = DockDecoration.evenPaddingPx(INNER, columns, tile, Float.MAX_VALUE);
            assertEquals("columns " + columns, gap, pad, 0.001f);
            float tileRadius = AppAdapter.cornerRadius(tile, DENSITY);
            float radius = DockDecoration.radiusPx(tileRadius, pad);
            assertEquals("columns " + columns, Math.min(pad, tileRadius), radius - tileRadius, 0.001f);
        }
    }
}