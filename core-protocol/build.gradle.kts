plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.coroutines.core)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.coroutines.test)
    testFixturesImplementation(libs.coroutines.core)
}
