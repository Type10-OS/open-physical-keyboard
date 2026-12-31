// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.app.backup.BackupAgent;
import android.app.backup.BackupDataInput;
import android.app.backup.BackupDataOutput;
import android.os.ParcelFileDescriptor;

/** Lets Android back up the file of res/xml/backup.xml, and puts it into effect when restored. */
public class ShortcutBackup extends BackupAgent {
    @Override
    public void onBackup(ParcelFileDescriptor oldState, BackupDataOutput data,
            ParcelFileDescriptor newState) {}

    @Override
    public void onRestore(BackupDataInput data, int appVersionCode,
            ParcelFileDescriptor newState) {}

    @Override
    public void onRestoreFinished() {
        AndroidKeys.get(this).announce();
    }
}
