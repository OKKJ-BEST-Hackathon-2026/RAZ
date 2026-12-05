// A3: AidStore w katalogu prywatnym aplikacji: filesDir/aid (jak DataStore w core/di/PlatformModule).
package eu.europa.ec.euidi.verifier.aid

import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

internal actual fun aidModule() = module {
    single { AidStore(FileSystem.SYSTEM, androidContext().filesDir.resolve("aid").toOkioPath()) }
}
