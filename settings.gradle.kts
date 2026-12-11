pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral(); maven { url = uri("https://raw.githubusercontent.com/kshoji/BLE-HID-Peripheral-for-Android/master/lib/repository") } } }
rootProject.name = "AhmetTVKumanda"
include(":app", ":blehid")
