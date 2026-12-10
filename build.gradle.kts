plugins {
    id("java-library")
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("com.sun.mail:jakarta.mail:2.0.1")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {


}
