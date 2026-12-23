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

val createSources = rootProject.layout.projectDirectory.dir("../build/generated/sources/addonDocumentation/create/kotlin")
val addonVersion = providers.fileContents(rootProject.layout.projectDirectory.dir(providers.gradleProperty("addonsCheckout").orElse("../../Compukters-Addons").get()).file("create/gradle.properties")).asText.map { properties ->
    Regex("(?m)^addonVersion\\s*=\\s*(\\S+)").find(properties)?.groupValues?.get(1)
        ?: error("Missing addonVersion in create/gradle.properties")
}

dokka {
    modulePath.set("create")
    dokkaSourceSets.create("create") {
        displayName.set("Compukters")
        sourceRoots.from(createSources)
        classpath.setFrom(files())
        enableKotlinStdLibDocumentationLink.set(false)
        enableJdkDocumentationLink.set(false)
    }
    dokkaPublications.html {
        moduleName.set("Create addon")
        moduleVersion.set(addonVersion)
    }
}
