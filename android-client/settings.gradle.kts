pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
    // The original Google WebRTC AAR was published to JCenter.
    maven("https://maven.aliyun.com/repository/jcenter") {
      content { includeVersion("org.webrtc", "google-webrtc", "1.0.32006") }
    }
  }
}

rootProject.name = "p2p-nas-transfer-android"
include(":app")
