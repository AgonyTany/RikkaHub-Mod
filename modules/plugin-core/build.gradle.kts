plugins { id("rikkahub.android.library") }
android { namespace = "me.rerere.mod.plugins.core" }
dependencies {
    api(project(":mod:plugin-api"))
    testImplementation(libs.junit)
}
