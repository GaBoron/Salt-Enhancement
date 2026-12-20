import com.xuncorp.spw.workshop.gradle.PluginPermission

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
    PluginPermissions = listOf(PluginPermission.CLASS_TRANSFORM)
}

tasks.named<Zip>("plugin") {
    archiveFileName.set("${project.name}-${project.version}.spmod")
}

configurations.testCompileOnly { extendsFrom(configurations.compileOnly.get()) }

val spwApp = providers.gradleProperty("spwApp")
val checkSidebar = tasks.register<JavaExec>("checkSidebar") {
    group = "verification"
    description = "Check sidebar bindings and rendering with an installed SPW app directory"
    dependsOn(tasks.testClasses)
    onlyIf("Supply -PspwApp=<SPW app directory>") { spwApp.isPresent }
    mainClass.set("dev.gaboron.enhancement.sidebar.SidebarChecksKt")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    classpath = sourceSets.test.get().output + sourceSets.main.get().output
    if (spwApp.isPresent) {
        val app = file(spwApp.get())
        classpath += files(app.resolve("ffmpeg-x64.dll"))
        systemProperty("skiko.library.path", app)
        systemProperty("compose.application.resources.dir", app.resolve("resources"))
    }
}

tasks.test {
    // The integration checks use SPW's own runtime in a separate JVM.
    dependsOn(checkSidebar)
    enabled = false
}
