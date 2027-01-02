package app.aether

import android.content.Context
import android.content.ContextWrapper
import java.io.File

/** Immutable per login. Even delayed writes keep their original destination. */
internal class ProfileContext(app: Context, private val profile: String) : ContextWrapper(app) {
    override fun getDatabasePath(name: String): File =
        if (File(name).isAbsolute) super.getDatabasePath(name) else super.getDatabasePath("$profile-$name")
    override fun getSharedPreferences(name: String, mode: Int) =
        super.getSharedPreferences("$profile-$name", mode)
    override fun getFilesDir(): File = super.getFilesDir().resolve(profile).apply { mkdirs() }
    override fun getCacheDir(): File = super.getCacheDir().resolve(profile).apply { mkdirs() }
}
