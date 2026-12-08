pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://s01.oss.sonatype.org/content/repositories/releases/")
    }
}

rootProject.name = "ChannelCinema"

include(":app")
include(":core:model")
include(":core:tdlib")
include(":core:telegram")
include(":core:database")
include(":core:streaming")
include(":core:transport-content")
include(":core:transport-http")
include(":core:players")
include(":core:playback")
include(":core:mediainfo")
include(":core:sync")
include(":core:botengine")
include(":testing")
