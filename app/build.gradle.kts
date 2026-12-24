import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// One keystore signs every build, so an update always installs over the
// existing app without wiping its data. It lives in signing/ (not in git).
val signingProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// The version lives in version.properties. Android only installs an update
// whose version code is higher than the installed one, so the code is
// computed from the version: 2.3.4 becomes 2003004.
val appVersion: String = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}.getProperty("version").trim()
val appVersionCode: Int = appVersion.split(".").map { it.toInt() }.let { (major, minor, patch) ->
    require(minor in 0..999 && patch in 0..999) { "minor and patch must be 0 to 999: $appVersion" }
    major * 1_000_000 + minor * 1_000 + patch
}

android {
    namespace = "com.alldeploy.gymtracker"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.alldeploy.gymtracker"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }
    signingConfigs {
        if (signingProps.containsKey("storeFile")) {
            create("shared") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        val shared = signingConfigs.findByName("shared")
        debug { if (shared != null) signingConfig = shared }
        release {
            // JGit and MINA sshd rely on reflection and resource bundles: no R8.
            isMinifyEnabled = false
            if (shared != null) signingConfig = shared
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
                "META-INF/eclipse.inf", "about.html", "plugin.properties", "OSGI-INF/**",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
}

/**
 * JGit reads files with InputStream methods that Android only has since 13 (API 33), and library
 * desugaring does not supply them. This sends those calls in JGit to StreamCompat, which does the
 * same with methods every supported Android version has.
 */
abstract class StreamCompatFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className.startsWith("org.eclipse.jgit.")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor {
        val api = instrumentationContext.apiVersion.get()
        return object : ClassVisitor(api, nextClassVisitor) {
            override fun visitMethod(
                access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
            ): MethodVisitor = object : MethodVisitor(api, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                    val replaced = opcode == Opcodes.INVOKEVIRTUAL && owner in STREAMS && name + descriptor in METHODS
                    if (replaced) {
                        val static = descriptor.replaceFirst("(", "(Ljava/io/InputStream;")
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/alldeploy/gymtracker/git/StreamCompat", name, static, false)
                    } else {
                        super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    }
                }
            }
        }
    }

    private companion object {
        val STREAMS = setOf("java/io/InputStream", "org/eclipse/jgit/util/io/SilentFileInputStream")
        val METHODS = setOf("readNBytes(I)[B", "readNBytes([BII)I", "readAllBytes()[B", "transferTo(Ljava/io/OutputStream;)J")
    }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(StreamCompatFactory::class.java, InstrumentationScope.ALL) {}
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(project(":git"))
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
