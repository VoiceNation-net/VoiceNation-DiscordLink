plugins {
    id("java-library")
    id("com.gradleup.shadow") version "9.2.2"
    id("xyz.jpenilla.run-velocity") version "3.1.0"
}

group = "de.voicecrack"
version = "1.2.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

configurations.configureEach {
    resolutionStrategy {
        force(
            "com.squareup.okhttp3:okhttp:4.12.1",
            "com.google.guava:guava:33.8.0-jre"
        )
    }
}

dependencies {
    compileOnly("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")
    compileOnly(fileTree("../VoiceNation-Core/build/libs") {
        include("VoiceNation-Core-*.jar")
        exclude("*-plain.jar")
    })
    annotationProcessor("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")

    implementation("net.dv8tion:JDA:5.3.0") {
        exclude(group = "club.minnced", module = "opus-java")
        exclude(group = "com.google.crypto.tink", module = "tink")
    }
    compileOnly("net.luckperms:api:5.4")
    compileOnly("de.hexaoxi:carbonchat-api:3.0.0-beta.39")
    compileOnly("org.jetbrains:annotations:26.0.2")
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")
    implementation("com.zaxxer:HikariCP:6.2.1")
    implementation("org.yaml:snakeyaml:2.3")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

configurations.named("testImplementation") {
    extendsFrom(configurations.named("compileOnly").get())
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    runVelocity {
        velocityVersion("3.4.0-SNAPSHOT")
    }

    shadowJar {
        archiveBaseName.set("VoiceNation-DiscordLink")
        archiveClassifier.set("")
        mergeServiceFiles()
        relocate("net.dv8tion.jda", "de.voicecrack.voiceNationDiscord.libs.jda")
        relocate("com.zaxxer.hikari", "de.voicecrack.voiceNationDiscord.libs.hikari")
        relocate("org.yaml.snakeyaml", "de.voicecrack.voiceNationDiscord.libs.snakeyaml")
    }

    jar {
        archiveClassifier.set("plain")
    }

    build {
        dependsOn(shadowJar)
    }

    test {
        useJUnitPlatform()
    }
}
