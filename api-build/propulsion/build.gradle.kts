/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

plugins {
    id("org.jetbrains.dokka")
}

repositories {
    mavenCentral()
}

val propulsionSources = rootProject.layout.projectDirectory.dir("../build/generated/sources/addonDocumentation/propulsion/kotlin")
val addonVersion = providers.fileContents(rootProject.layout.projectDirectory.dir(providers.gradleProperty("addonsCheckout").orElse("../../Compukters-Addons").get()).file("propulsion/gradle.properties")).asText.map { properties ->
    Regex("(?m)^addonVersion\\s*=\\s*(\\S+)").find(properties)?.groupValues?.get(1)
        ?: error("Missing addonVersion in propulsion/gradle.properties")
}

dokka {
    modulePath.set("propulsion")
    dokkaSourceSets.create("propulsion") {
        displayName.set("Compukters")
        sourceRoots.from(propulsionSources)
        classpath.setFrom(files())
        enableKotlinStdLibDocumentationLink.set(false)
        enableJdkDocumentationLink.set(false)
    }
    dokkaPublications.html {
        moduleName.set("Propulsion addon")
        moduleVersion.set(addonVersion)
    }
}
