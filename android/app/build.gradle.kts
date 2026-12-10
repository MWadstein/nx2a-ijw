// The phone app: nx2android's porter, running on the phone itself.
//
// The app is a shell: it unpacks the environment (the rootfs from the nixport payload, the toolchain and the
// tool's own tree) into its files folder, and runs the porter inside it. The UI is Android's own.
plugins {
    id("com.android.application")
    // The Compose compiler: from Kotlin 2.0 it is a plugin of its own
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

// Both the payload and the Vulkan driver loader are staged outside the source tree: they are large and not
// committed. build_apk.sh writes them to the cache it is given (NX2A_CACHE), which is shared by every worktree
// of a checkout. A path relative to the Gradle root would land in a worktree's own .cache instead — never
// populated by the build — so the APK would silently miss libadrenotools.so and the custom Vulkan driver would
// fail to load. Read the same cache the script wrote to; the checkout-local path stays the default for a plain
// Gradle invocation.
val cacheRoot = System.getenv("NX2A_CACHE")?.takeIf { it.isNotBlank() }
fun cachedDir(name: String) = rootProject.layout.projectDirectory.dir(
    cacheRoot?.let { "$it/$name" } ?: "../packaging/android-apk/.cache/$name"
)

// The payload (the environment in one archive) is built by packaging/android-apk/build_assets.py;
// the working tree the build stages the tool's tree in is .cache/assets, and the APK takes .cache/apk-assets.
val assetsDir = cachedDir("apk-assets")

// The Vulkan driver loader (libadrenotools.so), built by packaging/android-apk/build_adrenotools.py. It is the
// app's own native library: the host dlopens it by name, and the Android linker looks a bare name up in
// LD_LIBRARY_PATH, in the caller's DT_RUNPATH and in the namespace's default library paths — the app's native
// library folder is the only one of those the app controls.
val jniLibsDir = cachedDir("jniLibs")

// The app's own signing key: a keystore of the project's, so that every build of the app (this machine, CI, the
// release) carries the same signature and installs over the one before it. Android refuses an update whose
// signature differs (INSTALL_FAILED_UPDATE_INCOMPATIBLE), and the debug keystore of a machine is that machine's:
// two builds from two machines can never replace each other. The keystore is not in the repository: it lives in
// ~/.android/nx2a-ijw.keystore (or wherever NX2A_KEYSTORE points), with local credentials stored in
// ~/.android/nx2a-ijw.credentials (or NX2A_KEYSTORE_CREDENTIALS), and CI gets them from the secrets
// NX2A_KEYSTORE_B64 and NX2A_KEYSTORE_PASSWORD. Both debug and release builds require this key and never fall
// back to the default Android debug keystore.
fun envOf(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
val nx2aCredentialsFile = File(
    envOf("NX2A_KEYSTORE_CREDENTIALS")
        ?: "${System.getProperty("user.home")}/.android/nx2a-ijw.credentials"
)
val nx2aCredentials: Map<String, String> = if (nx2aCredentialsFile.isFile) {
    nx2aCredentialsFile.readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { line ->
            val idx = line.indexOf('=')
            line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
} else {
    emptyMap()
}
fun credOf(envName: String, credKey: String) =
    envOf(envName) ?: nx2aCredentials[credKey]?.takeIf { it.isNotBlank() }

val nx2aKeystore = File(
    credOf("NX2A_KEYSTORE", "keystore")
        ?: "${System.getProperty("user.home")}/.android/nx2a-ijw.keystore"
)
val nx2aKeystorePassword = credOf("NX2A_KEYSTORE_PASSWORD", "store_password")
val nx2aKeystoreAlias = credOf("NX2A_KEYSTORE_ALIAS", "alias") ?: "nx2a-ijw"
val nx2aKeyPassword = credOf("NX2A_KEY_PASSWORD", "key_password") ?: nx2aKeystorePassword

// -PnxLsfg=false: the host the app builds on the device is built without the frame generation (the lsfg/ folder):
// the host is then smaller and the frame generation reports that it is not in this build. The default is the current
// behaviour: the code is linked. The license is the same either way (GPL-3.0-or-later, android/NOTICE.md).
val nxLsfg = (project.findProperty("nxLsfg") as String?)?.toBooleanStrictOrNull() ?: true

// One revision source for the APK and its bundled porter.
val playerApiRevision = Regex("(?m)^PLAYER_API_REVISION = ([1-9][0-9]*)$")
    .find(rootProject.file("../porter/revision.py").readText())!!.groupValues[1].toInt()
val revisionSources = layout.buildDirectory.dir("generated/playerApiRevision")
val generatePlayerApiRevision by tasks.registering {
    inputs.file(rootProject.file("../porter/revision.py"))
    outputs.dir(revisionSources)
    doLast {
        val target = revisionSources.get().file("com/nx/android/domain/PlayerApiRevision.java").asFile
        target.parentFile.mkdirs()
        target.writeText("package com.nx.android.domain;\n\npublic final class PlayerApiRevision { public static final int CURRENT = $playerApiRevision; private PlayerApiRevision() {} }\n")
    }
}
// The list of the games the porter knows (docs/PORT_CHECKLIST.md): the build page shows it, so the
// doc goes into the app's assets. The doc is made from the profiles (docs/gen_tables.py) and copied
// here at build time: the app shows the list of the commit it was built from, and the repo keeps one
// copy of the list, not two.
val gameListAssets = layout.buildDirectory.dir("generated/gameList")
val copyGameList by tasks.registering(Copy::class) {
    from(rootProject.file("../docs/PORT_CHECKLIST.md"))
    into(gameListAssets.get().asFile.resolve("docs"))
    rename { "port_checklist.md" }
}

// The engine's descriptor (which release asset the assistant installs) is a few hundred bytes and
// belongs to every build, including -PnoPayload: a phone that already has the environment still
// needs it. It is copied on its own so the payload's absence does not take it away.
val agentAssets = layout.buildDirectory.dir("generated/agent")
val copyAgentJson by tasks.registering(Copy::class) {
    from(assetsDir.asFile.resolve("agent.json"))
    into(agentAssets.get().asFile)
}

// Guard against packing a stale .cache/apk-assets payload during a direct Gradle invocation.
// When -PnoPayload is omitted, every source under porter/ and nxnative/dm/ must be no newer than payload.pkg.
val checkPayloadFreshness by tasks.registering {
    doLast {
        if (project.hasProperty("noPayload") || project.hasProperty("allowStalePayload")) return@doLast
        val pkg = assetsDir.asFile.resolve("payload.pkg")
        if (!pkg.isFile) return@doLast
        val pkgTime = pkg.lastModified()
        val skipDirs = setOf("out", "gen", "__pycache__", ".git", ".venv", "build")
        val roots = listOf(rootProject.file("../porter"), rootProject.file("../nxnative/dm"))
        val stale = mutableListOf<String>()
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown()
                .onEnter { it.name !in skipDirs }
                .filter { it.isFile && it.lastModified() > pkgTime + 2000L }
                .take(5)
                .forEach { stale += it.relativeTo(rootProject.file("..")).path }
            if (stale.size >= 5) break
        }
        if (stale.isNotEmpty()) {
            throw org.gradle.api.GradleException(
                "Stale APK payload (${pkg.path} is older than ${stale.joinToString(", ")}). " +
                    "Run 'bash packaging/android-apk/build_apk.sh debug' to refresh assets, " +
                    "or pass '-PnoPayload' for a UI-only APK build."
            )
        }
    }
}

tasks.named("preBuild").configure { dependsOn(generatePlayerApiRevision, copyGameList, copyAgentJson, checkPayloadFreshness) }

android {
    namespace = "com.nx.android"
    compileSdk = 37

    signingConfigs {
        if (nx2aKeystore.isFile && nx2aKeystorePassword != null) {
            create("nx2a-ijw") {
                storeFile = nx2aKeystore
                storePassword = nx2aKeystorePassword
                keyAlias = nx2aKeystoreAlias
                keyPassword = nx2aKeyPassword
            }
        }
    }

    defaultConfig {
        // Our own id: the parent line used com.nx.android and the nx2Arm line uses com.nx.arm, so this app
        // never replaces either of them on a device and keeps its data to itself.
        applicationId = "com.nx.nx2a.ijw"
        minSdk = 26
        // SDK 29 from the platform enforces W^X for app data: the guest programs under files/rootfs could not
        // be exec'd at all. The app is not on Google Play (it ships as an APK from the project's releases).
        targetSdk = 28
        // The version the release's tag carries, without the "v": v1.0.0 -> 1.0.0. The last digit is the working
        // number: it goes up on every build until a major or minor change is forced. The update check compares the
        // two, so the app can tell which release is newer than the one running.
        versionCode = 28
        versionName = "1.0.4"
        ndk { abiFilters += listOf("arm64-v8a") }
        // -PnxLsfg=false: the host the app builds is built without the frame generation (the lsfg/ folder): the host
        // is then smaller and the frame generation reports that it is not in this build. The default is the current
        // behaviour: the code is linked. The license is the same either way (GPL-3.0-or-later, android/NOTICE.md).
        buildConfigField("boolean", "NX_LSFG", nxLsfg.toString())
    }

    sourceSets {
        getByName("main") {
            java.srcDir(revisionSources.get().asFile)
            // The list of the games the porter knows: copied into the assets by the task above
            assets.srcDir(gameListAssets.get().asFile)
            // The payload (the environment in one archive): built by packaging/android-apk/build_assets.py.
            // -PnoPayload leaves it out: a quick build of the app itself, for a phone that already has the
            // environment unpacked (the unpacked tree is in the app's own folder, so it survives the update).
            if (assetsDir.asFile.exists()) {
                if (project.hasProperty("noPayload")) {
                    // the payload is left out, but the engine's descriptor (copyAgentJson) still ships:
                    // without it the assistant would say the engine is not available in this build
                    assets.srcDir(agentAssets.get().asFile)
                } else {
                    assets.directories.add(assetsDir.asFile.absolutePath)
                }
            }
            // The Vulkan driver loader, in the app's own native library folder: the host dlopens it by name and
            // that folder is where the linker looks (jniLibs.useLegacyPackaging keeps it extracted there).
            if (jniLibsDir.asFile.exists()) {
                jniLibs.srcDir(jniLibsDir.asFile.absolutePath)
            }
        }
    }

    // The payload is big: no compression of the assets that are already compressed (the environment's archive),
    // and the whole thing is a single big blob the app unpacks on the first start.
    androidResources {
        noCompress += listOf("gz", "so", "zip", "pkg")
    }
    packaging {
        jniLibs.useLegacyPackaging = true
    }

    lint {
        // targetSdk = 28 is deliberate: SDK 29 and later enforce W^X for app data, and the guest programs
        // under files/rootfs could not be exec'd at all. This check only says the target is old - it is
        // not an error here, and it is the one check that stands between the tree and a release build.
        disable += "ExpiredTargetSdkVersion"
    }

    // The screen is Jetpack Compose (Material 3).
    buildFeatures {
        compose = true
        // The frame generation's switch (NX_LSFG) is read by the app: the host is built on the device when a game is
        // ported, and the copyleft component of that build is chosen here (see android/NOTICE.md).
        buildConfig = true
    }

    buildTypes {
        // Always sign both debug and release APKs with the project's nx2a-ijw keystore; never fall back to the
        // default Android debug keystore. Packaging tasks enforce this via checkSigningConfig below.
        getByName("debug") { signingConfig = signingConfigs.findByName("nx2a-ijw") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("nx2a-ijw")
        }
    }

    // the app's own network stack is the platform's (HttpURLConnection): the agent's engine runs in
    // the guest, not in this process, so there is no HTTP client here
    configurations.all {
        // The MCP SDK 0.17.x ships the io.modelcontextprotocol.json package in both mcp-core and mcp-json;
        // the assistant never speaks MCP on the phone, so one of the twins simply goes.
        exclude(group = "io.modelcontextprotocol.sdk", module = "mcp-json")
    }

    dependencies {
        implementation(platform("androidx.compose:compose-bom:2026.09.00"))
        implementation("androidx.compose.ui:ui")
        implementation("androidx.compose.ui:ui-tooling-preview")
        // The preview runtime: the IDE's Compose Preview renders the @Preview functions with it (debug only,
        // it never goes into the APK)
        debugImplementation("androidx.compose.ui:ui-tooling")
        implementation("androidx.compose.material3:material3")
        implementation("androidx.compose.material:material-icons-extended")
        // the assistant's answers are markdown (ADR-009): full renderer — tables, links, nested lists
        implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.46.0")
        implementation("com.mikepenz:multiplatform-markdown-renderer-coil3:0.46.0")
        // the agent drawer's frosted glass: the page behind is captured and blurred (API 31+,
        // older devices fall back to the solid tint)
        implementation("dev.chrisbanes.haze:haze:2.1.0")
        implementation("dev.chrisbanes.haze:haze-blur:2.1.0")
        implementation("androidx.activity:activity-compose:1.13.0")
        // keep these at the version the runtime graph resolves anyway: androidx.core 1.19 brings
        // lifecycle 2.11 in through the family's atomic group constraint, and the compile classpath
        // has to follow. It has to: 2.11 turned ViewModelStore.put's key from String into Object, so
        // a test compiled against 2.9 died with NoSuchMethodError against the 2.11 runtime
        implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
        implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
        implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
        implementation("androidx.hilt:hilt-lifecycle-viewmodel-compose:1.3.0")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
        implementation("com.google.dagger:hilt-android:2.60.1")
        ksp("com.google.dagger:hilt-compiler:2.60.1")
        // adb's wireless debugging pairing needs the TLS session's keying material, which the
        // platform's Conscrypt does not export: the app pairs with itself to switch off Android's
        // child-process limit (data/PhantomFix.kt)
        implementation("org.conscrypt:conscrypt-android:2.7.0")
        testImplementation("junit:junit:4.13.2")
        testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        // the porter's progress events and the data pack's manifest are JSON: the JVM tests parse them with
        // the real org.json (the android.jar the tests run against only has the stubs)
        testImplementation("org.json:json:20240303")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // AgentScope rides on OkHttp 5, whose -jvm and -android modules both carry the same native-image
        // descriptors (and the framework's server-side jars carry more desktop-only metadata): none of it
        // belongs in an APK.
        resources {
            excludes += "META-INF/native-image/**"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// The one boundary the build enforces: the ":play" process's liveness is the ledger's own fact
// (appstate/PlayerState.kt). The launch gate, the busy checks and the crash detection all ask the ledger,
// and no other file scans the process itself. data/Player.kt holds the scan; appstate/PlayerState.kt is the
// one consumer.
//
// The package directions in docs/ARCHITECTURE.md (domain/ stays free of Android, Compose, data/ and
// feature/; feature/ reaches for data/ through domain contracts) are design rules kept by review, not by
// the build.
val checkArchitectureBoundaries by tasks.registering {
    group = "verification"
    description = "Checks that only the player ledger asks whether the :play process is alive."
    doLast {
        val sourceRoot = file("src/main/java/com/nx/android")
        val processAliveAllowed = setOf("data/Player.kt", "appstate/PlayerState.kt")
        val processAliveViolations = sourceRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filterNot { it.relativeTo(sourceRoot).path in processAliveAllowed }
            .flatMap { source ->
                source.readLines().mapIndexedNotNull { index, line ->
                    if ("playProcessAlive" in line) "${source.relativeTo(sourceRoot)}:${index + 1}: $line" else null
                }
            }.toList()

        check(processAliveViolations.isEmpty()) {
            "Only the ledger (appstate/PlayerState.kt) may ask whether the :play process is alive:\n${processAliveViolations.joinToString("\n")}"
        }
    }
}

tasks.named("check") { dependsOn(checkArchitectureBoundaries) }

// The assets are merged before the preBuild runs when the build is only asked for the assets: the
// merge task waits for the copy itself, so the list is in the APK whatever the task graph looks like.
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(copyGameList)
}

// Fail fast before packaging any APK if the nx2a-ijw keystore or credentials are missing rather than
// producing an unsigned APK or falling back to Android's default debug keystore.
val checkSigningConfig by tasks.registering {
    group = "verification"
    description = "Verifies that the nx2a-ijw signing keystore and password are configured before packaging."
    doLast {
        if (!nx2aKeystore.isFile || nx2aKeystorePassword == null) {
            throw org.gradle.api.GradleException(
                "Missing nx2a-ijw signing credentials (keystore=${nx2aKeystore.path}, exists=${nx2aKeystore.isFile}, " +
                    "passwordPresent=${nx2aKeystorePassword != null}). Refusing to fall back to the debug keystore. " +
                    "Configure ${nx2aCredentialsFile.path} or set NX2A_KEYSTORE and NX2A_KEYSTORE_PASSWORD."
            )
        }
    }
}

tasks.matching {
    (it.name.startsWith("package") || it.name.startsWith("validateSigning")) &&
        (it.name.endsWith("Debug") || it.name.endsWith("Release"))
}.configureEach {
    dependsOn(checkSigningConfig)
}
