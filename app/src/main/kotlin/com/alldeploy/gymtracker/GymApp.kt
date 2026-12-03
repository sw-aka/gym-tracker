package com.alldeploy.gymtracker

import android.app.Application
import com.alldeploy.gymtracker.git.GitStore
import org.apache.sshd.common.util.io.PathUtils
import org.eclipse.jgit.util.FS
import java.io.File

/** Owns the long-lived objects of the app. There is one of each per process. */
class GymApp : Application() {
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

        store = GitStore(File(filesDir, "repo"))
        settings = Settings(this)
        vault = KeyVault(this)
        gym = GymRepository(store, { settings.visitGapHours.value }) { sync.onLocalCommit() }
        sync = SyncManager(this, store, vault, settings, home, gym)
        gym.load()
    }
}
