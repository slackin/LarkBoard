// AGP 9 compiles Kotlin itself; this is the version it uses (LiteRT-LM ships Kotlin 2.4 metadata).
buildscript {
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
