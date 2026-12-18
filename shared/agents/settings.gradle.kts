pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// Included by android/ and desktop/ as a composite build; substituted for com.localaistudio:agents.
rootProject.name = "agents"
