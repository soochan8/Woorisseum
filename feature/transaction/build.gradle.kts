plugins {
    id("woorisseum.compose.feature")
}

compose.resources {
    packageOfResClass = "com.woorisseum.feature.transaction.resources"
}

// Android Studio에서 이 모듈의 공통 Compose Preview를 렌더링한다.
dependencies {
    androidRuntimeClasspath(libs.compose.uiTooling)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Feature UI depends on domain contracts and the shared design system.
            implementation(project(":core:domain"))
            implementation(project(":core:designsystem"))

            implementation(libs.compose.animationCore)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.androidx.navigationevent.compose)
            implementation(libs.compose.material3)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.uiToolingPreview)

            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
        }
        androidMain.dependencies { implementation(libs.androidx.activity.compose) }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.koin.test)
        }
    }
}
