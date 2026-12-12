pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "HiPlay"
include(":common")
include(":mobile")
include(":shared")
include(":hicar-auth")

// `shared/src/main/jni` is built with ndk-build, and the NDK's make scripts do not accept a space in
// a path — on any host. The error it prints ("APP_BUILD_SCRIPT points to an unknown file") never
// names the cause, so a Windows checkout under e.g. `…\User Data\…` fails in a way that reads like a
// missing file. Say it before configuration instead.
check(!rootDir.absolutePath.contains(' ')) {
    "HiPlay cannot be built from a path containing a space.\n" +
        "  project: ${rootDir.absolutePath}\n" +
        "  reason:  the NDK's ndk-build rejects spaces in APP_BUILD_SCRIPT\n" +
        "  fix:     clone or move the project to a path without spaces, e.g. C:\\dev\\HiPlay"
}
