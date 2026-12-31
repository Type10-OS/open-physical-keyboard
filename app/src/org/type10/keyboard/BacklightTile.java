// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import static org.type10.keyboard.KeyboardSettings.BACKLIGHT;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick settings tile for the switch of the keyboard backlight on the page. */
public class BacklightTile extends TileService {
    /** Called whenever the tile comes into view. */
    @Override
    public void onStartListening() {
        showState();
    }

    @Override
    public void onClick() {
        KeyboardSettings.write(BACKLIGHT.key(), BACKLIGHT.read() == 1 ? "0" : "1");
        showState();
    }

    private void showState() {
        Tile tile = getQsTile();
        if (!KeyboardSettings.has("backlight.node")) {
            tile.setState(Tile.STATE_UNAVAILABLE);
        } else {
            tile.setState(BACKLIGHT.read() == 1 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        }
        tile.updateTile();
    }
}
