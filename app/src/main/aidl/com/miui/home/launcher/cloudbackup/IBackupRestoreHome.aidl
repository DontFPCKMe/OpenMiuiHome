package com.miui.home.launcher.cloudbackup;

import android.os.Bundle;
import android.net.Uri;

interface IBackupRestoreHome {
    List<Bundle> backupHome();
    boolean restoreHome(in List<Uri> files, in List<Uri> resources);
}
