import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

val versionCode = rootProject.extra["appVersionCode"] as Int
val versionName = rootProject.extra["appVersionName"] as String
val buildTime = System.currentTimeMillis()

configure<LibraryExtension> {
    namespace = "com.liuxiansheng.lyricon.app"
    compileSdk {
        version = release(rootProject.extra.get("compileSdkVersion") as Int)
    }

    defaultConfig {
        minSdk = rootProject.extra.get("minSdkVersion") as Int

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        buildConfigField("int", "VERSION_CODE", versionCode.toString())
        buildConfigField("String", "VERSION_NAME", "\"$versionName\"")
        buildConfigField("long", "BUILD_TIME", "${buildTime}L")
    }

    // 只有 standard 一个 flavor：`zh` 曾与它唯一的差别是一个无人读取的
    // BuildConfig 开关（ENABLE_CHINESE_CONVERSION），编出来的内容完全相同，
    // 留着只会让 root 的 :app:assembleDebug 把库编两遍。简繁转换走设置页 + opencc-lite。
    flavorDimensions += "locale"
    productFlavors {
        create("standard") {
            dimension = "locale"
            buildConfigField("boolean", "ENABLE_CHINESE_CONVERSION", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {
    implementation(project(":bridge"))
    implementation(project(":common"))
    implementation(project(":lyric:view"))
    implementation(project(":lyric:model"))
    // 打轴器（人工打轴）：同一 APK、同一图标，设置页里只有一行入口
    implementation(project(":axis"))

    implementation(libs.libxposed.service)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)

    // Compose + Miuix（MIUI 风格设置页）
    implementation(platform(libs.androidx.compose.bom))
    implementation("androidx.compose.material:material")
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.androidx.activity.compose)
    implementation(libs.miuix.android)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur)

    // COUI-Kit（ColorOS 17 凝光视效组件库）：走上游 Maven Central 坐标，
    // 版本号在 gradle/libs.versions.toml 的 coui 一行，上游发新版改一行即可跟。
    implementation(libs.coui)
    implementation(libs.coui.icons)
    implementation(libs.coui.material3)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
}
