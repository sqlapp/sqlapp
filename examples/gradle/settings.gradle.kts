pluginManagement {
    repositories {
        if (providers.gradleProperty("useLocalSqlapp").orNull == "true") mavenLocal()
        gradlePluginPortal()
    }
    plugins {
        id("dev.sqlapp.db") version providers.gradleProperty("sqlappVersion").get()
    }
}

rootProject.name = "sqlapp-gradle-example"
