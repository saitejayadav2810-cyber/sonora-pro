package com.sonora.audio

/** Build-time metadata sourced from Gradle [BuildConfig]. */
object BuildConstants {
    val JAMENDO_CLIENT_ID: String get() = BuildConfig.JAMENDO_CLIENT_ID
    val AUDIUS_APP_NAME: String get() = BuildConfig.AUDIUS_APP_NAME
    val VERSION_NAME: String get() = BuildConfig.VERSION_NAME
    val VERSION_CODE: Int get() = BuildConfig.VERSION_CODE
    val APPLICATION_ID: String get() = BuildConfig.APPLICATION_ID
}
