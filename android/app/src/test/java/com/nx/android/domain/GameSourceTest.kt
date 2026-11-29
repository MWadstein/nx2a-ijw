package com.nx.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Game files live in a cloud-drive directory: while such a file is incompletely downloaded, reads return it in pieces, so warn the player before porting. */
class GameSourceTest {

    @Test
    fun `a file in a netdisk folder is named`() {
        assertEquals("/QuarkDownloads/CloudDrive",
            GameSource.cloudFolder("/storage/emulated/0/Download/QuarkDownloads/CloudDrive/abc/歧路旅人0/x.xci"))
        assertEquals("/BaiduNetdiskDownload",
            GameSource.cloudFolder("/storage/emulated/0/Download/BaiduNetdiskDownload/game.nsp"))
    }

    @Test
    fun `an ordinary folder is not one`() {
        assertNull(GameSource.cloudFolder("/storage/emulated/0/Download/game.nsp"))
        assertNull(GameSource.cloudFolder("/storage/emulated/0/Download/GameCloud/game.nsp"))
    }
}
