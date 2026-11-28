package com.vandal.camrip.navigation

object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val EXPORT = "export"
    const val EDITOR = "editor/{projectId}"
    const val EFFECTS = "effects/{projectId}/{clipId}/{isImage}"

    fun editor(projectId: Long) = "editor/$projectId"
    fun effects(projectId: Long, clipId: Long, isImage: Boolean = false) = "effects/$projectId/$clipId/$isImage"
}
