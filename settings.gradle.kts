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

dependencyResolutionManagement {
    components {
        listOf(
                "Core",
                "Design",
                "Browser",
                "Donations",
                "FreetimeWarn",
                "Notifications",
                "Updater",
            )
            .forEach { module ->
                withModule("com.github.FreetimeMaker.Freetime-Core:$module") {
                    if (id.version == "4.1.0") {
                        listOf(
                                "androidApiElements-published",
                                "androidRuntimeElements-published",
                            )
                            .forEach { variant ->
                                withVariant(variant) {
                                    withFiles {
                                        removeAllFiles()
                                        addFile(
                                            "$module-${id.version}-android.aar",
                                        )
                                    }
                                }
                            }
                    }
                }
            }
    }
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
        }
    }
}

rootProject.name = "GeoWeather"

include(":app")
