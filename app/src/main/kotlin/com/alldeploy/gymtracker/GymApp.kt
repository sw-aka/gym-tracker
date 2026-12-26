package com.alldeploy.gymtracker

import android.app.Application
import androidx.core.content.pm.PackageInfoCompat
import com.alldeploy.gymtracker.git.GitStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.apache.sshd.common.util.io.PathUtils
import org.eclipse.jgit.util.FS
import java.io.File

/** Owns the long-lived objects of the app. There is one of each per process. */
class GymApp : Application() {
    /** Such as "1.4.1". */
    lateinit var versionName: String
        private set
    lateinit var store: GitStore
        private set
    lateinit var settings: Settings
        private set
    lateinit var vault: KeyVault
        private set
    lateinit var gym: GymRepository
        private set
    lateinit var sync: SyncManager
        private set

    override fun onCreate() {
        super.onCreate()
        // Android has no home folder. JGit and MINA sshd both look for one,
        // so point them at a private folder before either is used.
        val home = File(filesDir, "home").apply { mkdirs() }
        FS.DETECTED.setUserHome(home)
        PathUtils.setUserHomeFolderResolver { home.toPath() }

        val info = packageManager.getPackageInfo(packageName, 0)
        versionName = info.versionName.orEmpty()
        store = GitStore(File(filesDir, "repo"))
        settings = Settings(this)
        vault = KeyVault(this)
        gym = GymRepository(store, { settings.visitGapHours.value }) { sync.onLocalCommit() }
        sync = SyncManager(this, store, vault, settings, home, gym, PackageInfoCompat.getLongVersionCode(info).toInt())
        gym.load()
        CoroutineScope(Dispatchers.IO).launch {
            sync.checkSent()
            gym.tidy()
        }
    }
}
