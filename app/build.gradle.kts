import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.util.Properties
import java.util.zip.ZipFile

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

/**
 * Writes the licence notices of every library in the APK, from the resolved dependencies and
 * licences/components.txt. Fails when a library has no entry there, so none ships unnoticed.
 */
@CacheableTask
abstract class NoticesTask : DefaultTask() {
    /** Module ids (group:artifact:version) and the names of their files, in the same order. */
    @get:Input abstract val modules: ListProperty<String>
    @get:Input abstract val fileNames: ListProperty<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val libraries: ConfigurableFileCollection
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val texts: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val appLicence: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private class Entry(val matches: List<String>, val name: String, val copyright: String, val licence: String, val texts: List<String>, val source: String)

    @TaskAction
    fun write() {
        val byName = libraries.files.associateBy { it.name }
        val found = modules.get().zip(fileNames.get()).distinct().sortedBy { it.first }
        val folder = texts.get().asFile
        val entries = folder.resolve("components.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val f = line.split(" | ").map { it.trim() }
            require(f.size == 6) { "licences/components.txt needs 6 columns: $line" }
            Entry(f[0].split(" ").filter { it != "-" }, f[1], f[2], f[3], f[4].split(" "), f[5])
        }
        fun Entry.covers(id: String): Boolean {
            val (group, artifact) = id.split(":")
            return matches.any { m ->
                if (m.endsWith(".*")) group.startsWith(m.dropLast(1)) else m == group || m == "$group:$artifact"
            }
        }
        val missing = found.map { it.first }.filter { id -> entries.none { it.covers(id) } }
        if (missing.isNotEmpty()) {
            throw GradleException("Add these libraries to licences/components.txt with their licence: " + missing.joinToString())
        }

        val shared = linkedMapOf<String, MutableList<String>>()
        val out = StringBuilder(INTRO)
        for (entry in entries) {
            val mine = found.filter { entry.covers(it.first) }
            if (entry.matches.isNotEmpty() && mine.isEmpty()) continue
            out.append("\n").append(RULE).append(entry.name).append("\n").append(entry.copyright).append("\n")
            out.append("Licence: ").append(entry.licence).append("\nSource: ").append(entry.source).append("\n")
            mine.forEach { out.append("- ").append(it.first).append("\n") }
            val inside = entry.texts.filter { it.startsWith("jar:") }.map { it.removePrefix("jar:") }
            val own = mutableSetOf<String>()
            for ((id, file) in mine) ZipFile(byName.getValue(file)).use { zip ->
                val notices = zip.entries().asSequence().map { it.name }.filter { it.startsWith("META-INF/NOTICE") }.toList()
                if (!inside.containsAll(notices)) throw GradleException("$id ships $notices: name it in licences/components.txt")
                for (path in inside) {
                    val item = zip.getEntry(path) ?: throw GradleException("$id has no $path: check licences/components.txt")
                    val raw = zip.getInputStream(item).readBytes().toString(Charsets.UTF_8)
                    own += tidy(if (path.endsWith(".html")) plain(raw) else raw)
                }
            }
            own.forEach { out.append("\n").append(it) }
            entry.texts.filterNot { it.startsWith("jar:") }.forEach { shared.getOrPut(it) { mutableListOf() } += entry.name }
        }
        for ((file, names) in shared) {
            out.append("\n").append(RULE).append("Licence text for: ").append(names.joinToString()).append("\n\n")
            out.append(tidy(folder.resolve(file).readText()))
        }
        val dir = outputDir.get().asFile
        dir.resolve(NOTICES).writeText(out.toString())
        appLicence.files.forEach { it.copyTo(dir.resolve("LICENSE.txt"), overwrite = true) }
    }

    private fun tidy(text: String) =
        text.replace("\r", "").replace("\u000c", "").lines().joinToString("\n") { it.trimEnd() }.trim('\n') + "\n"

    private fun plain(html: String): String = html
        .replace(Regex("(?is)<head.*?</head>|<!--.*?-->"), "")
        .replace(Regex("(?i)<(p|h[1-6]|div|hr|li|ul|table)\\b[^>]*>"), "\n\n")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?s)<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
        .lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n")

    companion object {
        const val NOTICES = "THIRD-PARTY-NOTICES.txt"
        private val RULE = "=".repeat(70) + "\n"
        private const val INTRO = "Third-party notices for Gym Tracker\n\n" +
            "The app contains the libraries, code and font below. Each one stays under\n" +
            "its own licence.\n"
    }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(StreamCompatFactory::class.java, InstrumentationScope.ALL) {}

    val name = variant.name.replaceFirstChar { it.uppercase() }
    val notices = tasks.register<NoticesTask>("write${name}Notices") {
        for (configuration in listOf(variant.runtimeConfiguration, configurations.getByName("coreLibraryDesugaring"))) {
            val artifacts = configuration.incoming.artifactView { componentFilter { it is ModuleComponentIdentifier } }.artifacts
            modules.addAll(artifacts.resolvedArtifacts.map { all -> all.map { it.id.componentIdentifier.displayName } })
            fileNames.addAll(artifacts.resolvedArtifacts.map { all -> all.map { it.file.name } })
            libraries.from(artifacts.artifactFiles)
        }
        texts = rootProject.layout.projectDirectory.dir("licences")
        appLicence.from(rootProject.files("LICENSE").filter { it.exists() })
    }
    variant.sources.assets?.addGeneratedSourceDirectory(notices, NoticesTask::outputDir)

    if (variant.name == "release") {
        val written = notices.flatMap { it.outputDir.file(NoticesTask.NOTICES) }
        val committed = rootProject.file(NoticesTask.NOTICES)
        tasks.register("updateNotices") {
            description = "Writes ${NoticesTask.NOTICES} from the libraries in the release build."
            val from = written
            inputs.file(from)
            doLast { from.get().asFile.copyTo(committed, overwrite = true) }
        }
        val check = tasks.register("checkNotices") {
            description = "Fails when ${NoticesTask.NOTICES} does not match the libraries in the release build."
            val from = written
            inputs.file(from)
            doLast {
                if (!committed.exists() || committed.readText() != from.get().asFile.readText()) {
                    throw GradleException("${committed.name} is out of date. Run: ./gradlew :app:updateNotices")
                }
            }
        }
        tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(check) }
    }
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
