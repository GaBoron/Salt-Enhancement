import com.xuncorp.spw.workshop.gradle.PluginPermission
import java.util.UUID

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("com.xuncorp.spw.workshop") version "0.1.0-dev25"
}

group = "dev.gaboron"
kotlin {
    jvmToolchain(25)
    compilerOptions.freeCompilerArgs.add("-jvm-default=no-compatibility")
    sourceSets.test { kotlin.setSrcDirs(listOf("test")) }
}

dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev25") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("org.jetbrains.compose.foundation:foundation-desktop:1.13.0-rc01")
    compileOnly("io.github.moriafly:salt-ui-desktop:3.1.0-alpha02") { isTransitive = false }
    compileOnly("net.java.dev.jna:jna-platform:5.18.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("com.github.houbb:pinyin:0.4.0")
}

spmod {
    PluginClass = "dev.gaboron.enhancement.EnhancementPlugin"
    PluginId = "dev.gaboron.enhancement"
    PluginName = "Salt Enhancement"
    PluginProvider = "GaBoron"
    PluginVersion = project.version.toString()
    PluginDescription = "为 SPW 提供易用性增强，可在配置菜单中按需开启各项功能。"
    PluginHasConfig = true
    PluginOpenSourceUrl = "https://github.com/GaBoron/Salt-Enhancement"
    PluginPermissions = listOf(
        PluginPermission.CLASS_TRANSFORM,
        PluginPermission.KEY_BINDINGS,
        PluginPermission.LIBRARY_READ,
        PluginPermission.LIBRARY_WRITE
    )
}

// Use the .NET Framework compiler shipped with Windows. The client needs no SDK at runtime.
val cliExecutable = layout.buildDirectory.file("libs/spw.exe")
val compiler = file("${System.getenv("SystemRoot")}/Microsoft.NET/Framework64/v4.0.30319/csc.exe")
val buildCli = tasks.register<Exec>("buildCli") {
    val sources = fileTree("src/cli") { include("*.cs") }
    val license = file("LICENSE")
    inputs.files(sources)
    inputs.file(license)
    outputs.file(cliExecutable)
    commandLine(compiler, "/nologo", "/optimize+", "/codepage:65001",
        "/resource:$license,LICENSE", "/out:${cliExecutable.get().asFile}")
    args(sources.files)
}

// Only the test launcher can redirect installation to a disposable user profile.
val cliFixture = layout.buildDirectory.file("cli-test/CliTestProfile.exe")
val buildCliFixture = tasks.register<Exec>("buildCliFixture") {
    val sources = fileTree("src/cli") {
        include("*.cs")
        exclude("Spw.cs")
    } + files("test/CliTestProfile.cs")
    inputs.files(sources)
    outputs.file(cliFixture)
    commandLine(compiler, "/nologo", "/codepage:65001", "/out:${cliFixture.get().asFile}")
    args(sources.files)
}

tasks.named<Zip>("plugin") {
    archiveFileName.set("${project.name}-${project.version}.spmod")
    from("LICENSE", "THIRD_PARTY_NOTICES.md")
    from(buildCli)
}

configurations.testCompileOnly { extendsFrom(configurations.compileOnly.get()) }

val spwApp = providers.gradleProperty("spwApp")
fun hostCheck(name: String, entry: String, purpose: String) = tasks.register<JavaExec>(name) {
    group = "verification"
    description = purpose
    dependsOn(tasks.testClasses)
    onlyIf("Supply -PspwApp=<SPW app directory>") { spwApp.isPresent }
    mainClass.set("dev.gaboron.enhancement.$entry")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    classpath = sourceSets.test.get().output + sourceSets.main.get().output + configurations.runtimeClasspath.get() + configurations.getByName("embeddedHooks")
    if (spwApp.isPresent) {
        val app = file(spwApp.get())
        classpath += files(app.resolve("ffmpeg-x64.dll"))
        systemProperty("skiko.library.path", app)
        systemProperty("compose.application.resources.dir", app.resolve("resources"))
    }
}

val checkSidebar = hostCheck("checkSidebar", "sidebar.SidebarChecksKt", "Check sidebar bindings and rendering")
val checkShortcuts = hostCheck("checkShortcuts", "shortcuts.ShortcutChecksKt", "Check optional SPW keyboard actions")
val checkCli = hostCheck("checkCli", "cli.CliChecksKt", "Check the Windows CLI and SPW playback commands")
checkCli.configure {
    dependsOn(buildCli, buildCliFixture)
    args(cliExecutable.get().asFile, cliFixture.get().asFile)
    environment("SPW_CLI_INSTANCE", "check-" + UUID.randomUUID())
}
val checkPosition = hostCheck("checkPosition", "player.PositionChecksKt", "Check playback position across SPW restarts")
val checkLibraryRefresh = hostCheck("checkLibraryRefresh", "library.LibraryRefreshChecksKt", "Check startup music library refresh")
val checkAlphabetIndex = hostCheck("checkAlphabetIndex", "library.AlphabetIndexChecksKt", "Check alphabet index rail, bindings and smooth scroll")
val checkPinyinSearch = hostCheck("checkPinyinSearch", "library.PinyinSearchChecksKt", "Check library pinyin search hooks and matcher")
val checkTrackHoverQueue = hostCheck("checkTrackHoverQueue", "library.TrackHoverQueueChecksKt", "Check track row hover quick-queue hooks and UI")
val checkShuffleQueue = hostCheck("checkShuffleQueue", "player.ShuffleQueueChecksKt", "Check random playback order and queue selection")
val checkPlayerBar = hostCheck("checkPlayerBar", "player.PlayerBarChecksKt", "Check player bar navigation, labels and seek bar motion")
val checkSeekPreviewLyrics = hostCheck("checkSeekPreviewLyrics", "player.SeekPreviewLyricsChecksKt", "Check seek bar hover popup lyrics preview")
val checkLyricsCopy = hostCheck("checkLyricsCopy", "player.LyricsCopyChecksKt", "Check the SPW lyrics submenu and clipboard formats")
val checkAutoCenterCover = hostCheck("checkAutoCenterCover", "player.AutoCenterCoverChecksKt", "Check SPW cover centering and lyrics visibility")
val checkKeepAwake = hostCheck("checkKeepAwake", "power.KeepAwakeChecksKt", "Check foreground player power requests")
val checkSmtc = hostCheck("checkSmtc", "smtc.RestartChecksKt", "Check SMTC lyrics and the SaltUI manual restart notice")
val checkPluginUpdates = hostCheck("checkPluginUpdates", "updates.PluginUpdateChecksKt", "Check Store plugin updates and release links")
checkPluginUpdates.configure {
    val plugin = tasks.named<Zip>("plugin")
    dependsOn(plugin)
    args(plugin.get().archiveFile.get().asFile)
}
hostCheck("checkAudio", "audio.AudioChecksKt", "Check audio hooks and decode generated samples with SPW and FFmpeg")
hostCheck("identityCheck", "smtc.IdentityChecksKt", "Exercise temporary Windows shortcuts and a unique HKCU test ID")

tasks.test {
    // The integration checks use SPW's own runtime in a separate JVM.
    dependsOn(checkSidebar, checkPlayerBar, checkSeekPreviewLyrics, checkShuffleQueue, checkLyricsCopy, checkAutoCenterCover, checkKeepAwake, checkShortcuts,
        checkPosition, checkLibraryRefresh, checkAlphabetIndex, checkPinyinSearch, checkTrackHoverQueue, checkSmtc, checkPluginUpdates, checkCli)
    enabled = false
}

val hookVersion = providers.gradleProperty("spwHookHelperVersion").orNull?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: error("Missing spwHookHelperVersion in gradle.properties")
val embeddedHooks = configurations.create("embeddedHooks") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(embeddedHooks.name, "io.github.gaboron:spw-hook-helper:$hookVersion")
configurations.compileOnly { extendsFrom(embeddedHooks) }
configurations.testImplementation { extendsFrom(embeddedHooks) }

val verifyEmbeddedHooks = tasks.register("verifyEmbeddedHooks") {
    val expected = "spw-hook-helper-$hookVersion.jar"
    val jars = embeddedHooks.elements
    inputs.files(jars)
    doLast {
        val jar = jars.get().single().asFile
        check(jar.name == expected) {
            "SPW Hook Helper version mismatch: expected $expected from gradle.properties, got ${jar.name} ($jar)"
        }
    }
}
tasks.named("compileKotlin") { dependsOn(verifyEmbeddedHooks) }

tasks.named<Zip>("plugin") {
    into("classes") {
        from(embeddedHooks.elements.map { files ->
            val jar = files.single().asFile
            check(jar.name == "spw-hook-helper-$hookVersion.jar") { "Unexpected SPW Hook Helper: $jar" }
            zipTree(jar)
        })
        include("io/github/gaboron/spwhooks/**", "META-INF/spw-hook-helper.kotlin_module")
    }
}
