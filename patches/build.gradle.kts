group = "app.flip"

patches {
    about {
        name = "NetMirror Patches"
        description = "Saves a copy of every NetMirror download to Movies/NetMirror"
        source = "https://github.com/abegumbo-ui/netmirror-patches"
        author = "abegumbo-ui"
        contact = "na"
        website = "https://github.com/abegumbo-ui/netmirror-patches"
        license = "GPLv3"
    }
}

// Separate configuration so gson is available at runtime for the
// generatePatchesList task but never bundled into the APK.
val patchListGeneratorClasspath = configurations.create("patchListGeneratorClasspath")

dependencies {
    compileOnly(libs.gson)
    patchListGeneratorClasspath(libs.gson)
}

tasks {
    register<JavaExec>("generatePatchesList") {
        description = "Build patch with patch list"

        dependsOn(build)

        classpath = sourceSets["main"].runtimeClasspath + patchListGeneratorClasspath
        mainClass.set("util.PatchListGeneratorKt")
    }

    // Used by gradle-semantic-release-plugin.
    publish {
        dependsOn("generatePatchesList")
    }
}


