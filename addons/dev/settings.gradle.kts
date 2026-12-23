/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

check(JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_25)) {
    "Compukters addon development requires Gradle to run on JDK 25 or newer; current JVM is ${System.getProperty("java.version")}."
}

pluginManagement {
    repositories {
        mavenCentral()
        maven("https://maven.architectury.dev/")
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases/")
        gradlePluginPortal()
    }
    plugins {
        id("org.jetbrains.kotlin.jvm") version "2.4.10"
        id("dev.architectury.loom") version "1.17.495"
        id("org.jmailen.kotlinter") version "5.7.1"
    }
}

includeBuild("../..") {
    name = "Compukters"
    dependencySubstitution {
        substitute(module("ru.lazyhat.compukters:compukters-addon-api"))
            .using(project(":addon-api"))
        substitute(module("ru.lazyhat.compukters:compukters-addon-neoforge-1.21.1"))
            .using(project(":v1_21_1-addon-neoforge-api"))
    }
}

val addons = file(providers.gradleProperty("addonsCheckout").orElse("../../../Compukters-Addons").get()).canonicalFile
check(addons.resolve("settings.gradle.kts").isFile) {
    "Set -PaddonsCheckout to the Compukters-Addons checkout or clone it beside Compukters."
}
gradle.extra["addonsCheckout"] = addons.absolutePath
gradle.startParameter.projectProperties = gradle.startParameter.projectProperties + mapOf(
    "compuktersWorkspace" to file("../..").canonicalPath,
    "compuktersDependencyMode" to "workspace",
    "compuktersAddons" to "create,createaddition,sable,propulsion,cosmonautics",
)
includeBuild(addons) { name = "Compukters-Addons" }
rootProject.name = "compukters-addons-dev"
