/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.share

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Telephony
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PublicFiles
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/** MIME types offered by the share sheet. */
object ShareMime {
    const val TEXT = "text/plain"
    const val IMAGE = "image/png"
    const val VIDEO = "video/mp4"
}

/** One place that the listener can share to, in the order of the share sheet's row. */
internal class SharePlace(
    val id: String,
    private val packages: List<String> = emptyList(),
    /** How the name of the app's screen begins that takes what is shared: for one part of an app, and for apps with other package names. */
    private val screens: List<String> = emptyList(),
    /** What the place is called when that is not the name of the app. */
    val label: String? = null,
    /** Whether the app is made for pictures, so it is given the card and not a link. */
    val takesCard: Boolean = false,
) {
    fun find(doors: List<ShareDoor>): ShareDoor? =
        doors.firstOrNull { door -> screens.any(door.screen::startsWith) } ?: doors.firstOrNull { it.packageName in packages }
}

/** A screen of an installed app that takes what is shared. */
internal data class ShareDoor(val packageName: String, val screen: String)

/** An installed app of the share sheet's row, with its screen for each type of content that it takes. */
internal class ShareApp(
    val place: SharePlace,
    val packageName: String,
    private val screens: Map<String, String>,
    val label: String = "",
    val icon: Bitmap? = null,
) {
    fun takes(mimeType: String): Boolean = mimeType in screens

    fun component(mimeType: String) = ComponentName(packageName, screens.getValue(mimeType))
}

/** Finds the installed apps that take a link, a picture or a video, and hands these over to them. */
internal object ShareApps {
    private val TYPES = listOf(ShareMime.TEXT, ShareMime.IMAGE, ShareMime.VIDEO)

    private fun places(sms: String?) = listOf(
        SharePlace("stories", screens = listOf("com.instagram.share.handleractivity.StoryShareHandlerActivity"), label = "Stories", takesCard = true),
        SharePlace("sms", listOfNotNull(sms, "com.google.android.apps.messaging", "com.samsung.android.messaging"), label = "SMS"),
        SharePlace("messages", screens = listOf("com.instagram.direct.share.handler."), label = "Messages"),
        SharePlace("whatsapp", listOf("com.whatsapp")),
        SharePlace("discord", listOf("com.discord"), listOf("com.discord.share.ShareActivity")),
        SharePlace("messenger", listOf("com.facebook.orca")),
        SharePlace("snapchat", listOf("com.snapchat.android"), takesCard = true),
        SharePlace("telegram", listOf("org.telegram.messenger")),
        SharePlace("x", listOf("com.twitter.android"), listOf("com.twitter.composer.ComposerActivity")),
        SharePlace("facebook", listOf("com.facebook.katana")),
        SharePlace("tiktok", listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), takesCard = true),
    )

    /** The places that one of the [doors] leads to, which are given for each type of content. */
    fun arrange(doors: Map<String, List<ShareDoor>>, sms: String? = null): List<ShareApp> = places(sms).mapNotNull { place ->
        val found = doors.mapNotNull { (type, all) -> place.find(all)?.let { type to it } }
        val app = found.firstOrNull()?.second?.packageName ?: return@mapNotNull null
        ShareApp(place, app, found.filter { it.second.packageName == app }.associate { it.first to it.second.screen })
    }

    /** The installed places with their icons and names. Blocking. */
    fun load(context: Context, iconSizePx: Int): List<ShareApp> {
        val pm = context.packageManager
        val doors = TYPES.associateWith { type ->
            runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(type), 0) }.getOrDefault(emptyList())
                .filter { it.activityInfo.exported }
                .map { ShareDoor(it.activityInfo.packageName, it.activityInfo.name) }
        }
        val sms = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        return arrange(doors, sms).mapNotNull { app ->
            val info = runCatching { pm.getApplicationInfo(app.packageName, 0) }.getOrNull() ?: return@mapNotNull null
            ShareApp(
                app.place,
                app.packageName,
                TYPES.filter(app::takes).associateWith { app.component(it).className },
                label = app.place.label?.let(Lang::t) ?: pm.getApplicationLabel(info).toString(),
                icon = runCatching { roundIcon(pm.getApplicationIcon(info), iconSizePx) }.getOrNull(),
            )
        }
    }

    /** Copies plain text to the system clipboard. */
    fun copyText(context: Context, text: String): Boolean = runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
        manager.setPrimaryClip(ClipData.newPlainText("Share", text))
        true
    }.getOrDefault(false)

    /** Copies a content URI (image or video) to the system clipboard with its MIME type. */
    fun copyMediaUri(context: Context, label: String, uri: Uri): Boolean = runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
        manager.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri))
        true
    }.getOrDefault(false)

    /** Shares plain text to a specific [target] app, or to the system chooser when [target] is null. */
    fun shareText(context: Context, text: String, subject: String? = null, target: ShareApp? = null): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = ShareMime.TEXT
            putExtra(Intent.EXTRA_TEXT, text)
            if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
        }
        return send(context, send, target)
    }

    /** Shares a content [uri] of [mimeType] to a specific [target] app, or to the system chooser when null. */
    fun shareMedia(context: Context, uri: Uri, mimeType: String, target: ShareApp? = null): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(null, uri)
        }
        if (target != null) {
            runCatching { context.grantUriPermission(target.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        return send(context, send, target)
    }

    private fun send(context: Context, send: Intent, target: ShareApp?): Boolean =
        launch(context, if (target != null) send.setComponent(target.component(send.type!!)) else Intent.createChooser(send, Lang.t("Share")))

    /** Saves [bitmap] as a PNG into Pictures/Spotishit through MediaStore (or PublicFiles below API 29). */
    fun saveImageToGallery(context: Context, bitmap: Bitmap, title: String): Boolean {
        val clean = safeFileName(title, "lyrics")
        val name = "spotishit-$clean-${System.currentTimeMillis()}.png"
        val folder = "${Environment.DIRECTORY_PICTURES}/Spoti"
        val write: (OutputStream) -> Unit = { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IOException("Image write failed")
            }
        }
        return runCatching {
            if (PublicFiles.direct) {
                if (!PublicFiles.allowed(context, ask = true)) return false
                PublicFiles.create(context, folder, name) { write(it) }
                return true
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, ShareMime.IMAGE)
                put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            try {
                resolver.openOutputStream(uri)?.use(write) ?: throw IOException("No stream")
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            true
        }.getOrDefault(false)
    }

    /** Saves an MP4 [file] into Movies/Spotishit through MediaStore (or PublicFiles below API 29). */
    fun saveVideoToGallery(context: Context, file: File, title: String): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val clean = safeFileName(title, "lyrics")
        val name = "spotishit-$clean-${System.currentTimeMillis()}.mp4"
        val folder = "${Environment.DIRECTORY_MOVIES}/Spoti"
        val copy: (OutputStream) -> Unit = { out ->
            FileInputStream(file).use { input -> input.copyTo(out) }
        }
        return runCatching {
            if (PublicFiles.direct) {
                if (!PublicFiles.allowed(context, ask = true)) return false
                PublicFiles.create(context, folder, name) { copy(it) }
                return true
            }
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, ShareMime.VIDEO)
                put(MediaStore.Video.Media.RELATIVE_PATH, folder)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            try {
                resolver.openOutputStream(uri)?.use(copy) ?: throw IOException("No stream")
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            true
        }.getOrDefault(false)
    }

    private fun launch(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun safeFileName(raw: String, fallback: String): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(32)
        return cleaned.ifEmpty { fallback }
    }

    /** The icon as a full circle: of one with layers, which reach over its edges, the part that every phone shows. */
    private fun roundIcon(drawable: Drawable, sizePx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (drawable is AdaptiveIconDrawable) {
            val over = (sizePx * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
            for (layer in listOf(drawable.background, drawable.foreground)) {
                layer?.setBounds(-over, -over, sizePx + over, sizePx + over)
                layer?.draw(canvas)
            }
        } else {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
        }
        return bitmap
    }
}
