plugins { java }
group = "dev.forma"
version = "0.1.0"
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}
dependencies {
    compileOnly("io.papermc.paper:paper-api:${providers.gradleProperty("paperVersion").orElse("26.3.build.+").get()}")
}
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }
tasks.jar { archiveFileName.set("FormaReplay.jar") }
