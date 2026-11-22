plugins {
    id("com.android.application")
}

// A stand-in "other VPN" app, which also does lookups like any normal app. Test only, never released.
android {
    namespace = "com.fake.vpn"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fake.vpn"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
