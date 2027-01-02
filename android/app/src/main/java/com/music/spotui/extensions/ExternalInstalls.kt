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
package com.music.spotui.extensions

import android.content.Context
import android.util.Log
import com.music.spotui.orpheon.OrpheonInstaller
import com.music.spotui.orpheon.OrpheonManifest
import com.music.spotui.orpheon.OrpheonPackageStore
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleVerificationResult
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.ExternalBundleDecision
import com.music.spotui.plugin.host.bundle.ExternalBundleVerifier
import com.music.spotui.plugin.host.bundle.ExternalLinkDecision
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The install sheet for an extension that was opened from outside the app, a
 * `spotishit://extension/<id>` link or an `.sxt` file, and for one from another developer's
 * repository. It checks the extension, shows what it is and who made it, and installs it when the
 * listener confirms.
 */
internal class ExternalInstalls(
    private val context: Context,
    private val hostProvider: () -> PluginHost?,
    private val preferences: ExtensionPreferences,
    private val catalogs: CatalogStore,
    private val installer: ExtensionInstaller,
    private val refreshCatalog: suspend (force: Boolean) -> Unit,
) {
    private val _state = MutableStateFlow<ExternalInstallState?>(null)

    /** What the sheet shows, or null while it is closed. */
    val state: StateFlow<ExternalInstallState?> = _state.asStateFlow()

    /** What a tap on Install does. */
    @Volatile
    private var pending: Pending? = null

    /** The files that are deleted when the sheet closes: a copy of the opened file, and its icon. */
    @Volatile
    private var temporaryFiles: List<File> = emptyList()

    /** Shows the catalog entry [id] that a link names. */
    suspend fun openLink(id: String) {
        reset()
        val cleanId = id.trim()
        if (cleanId.isEmpty()) {
            _state.value = ExternalInstallState.Refused(name = null, reason = "This extension link is invalid.")
            return
        }
        _state.value = ExternalInstallState.Loading
        if (catalogs.current?.extensions.orEmpty().none { it.id == cleanId }) {
            refreshCatalog(true)
        }
        val catalog = catalogs.current
        val decision = ExternalBundleVerifier.verifyCatalogLink(
            extensionId = cleanId,
            catalog = catalog,
            officialKeys = catalogs.officialKeys(catalog),
        )
        _state.value = when (decision) {
            is ExternalLinkDecision.Refused -> ExternalInstallState.Refused(
                name = decision.name,
                reason = decision.reason,
                iconUrl = decision.catalogEntry?.iconUrl,
                brandColor = decision.catalogEntry?.brandColor,
            )
            is ExternalLinkDecision.Allowed -> {
                pending = Pending.FromCatalog(decision.entry)
                ExternalInstallState.Ready(previewOf(decision))
            }
        }
    }

    /** Shows the bundle in [file], which is deleted with the sheet when [deleteFileOnDismiss] is set. */
    suspend fun openFile(file: File, displayName: String?, deleteFileOnDismiss: Boolean) {
        reset()
        val temporary = mutableListOf<File>()
        if (deleteFileOnDismiss) temporary += file
        temporaryFiles = temporary
        _state.value = ExternalInstallState.Loading
        if (catalogs.current == null) {
            refreshCatalog(false)
        }
        val checked = withContext(Dispatchers.IO) { check(file, displayName, temporary) }
        temporaryFiles = temporary.toList()
        _state.value = checked
    }

    /** Shows the package of [extension] as it was downloaded, so what is installed is what was shown. */
    suspend fun openFound(extension: FoundExtension) = openDownloaded(extension.manifest.name, extension.iconUrl) { zip ->
        val manifest = OrpheonInstaller.download(context, extension, zip)
        Pending.FromRepository(zip, extension.origin.source, previewOf(manifest, extension.iconUrl, extension.repository.owner, extension.repository.page, zip))
    }

    /** Shows the package at [address], which the listener typed: a repository or a `.zip`. */
    suspend fun openAddress(address: String) = openDownloaded(name = null, iconUrl = null) { zip ->
        OrpheonInstaller.download(address, zip)
        val manifest = OrpheonPackageStore(context).manifestOf(zip)
        val repository = ExtensionRepository.of(address)
        val page = repository?.page ?: address.trim()
        val icon = repository?.file(null, manifest.icon ?: "icon.png")
        val owner = repository?.owner ?: page.substringAfter("://").substringBefore('/')
        Pending.FromRepository(zip, "address:${address.trim()}", previewOf(manifest, icon, owner, page, zip))
    }

    /** Shows the Orpheon package in [file], which the listener chose and which moves away from there. */
    suspend fun openPackage(file: File, displayName: String) = openDownloaded(displayName, iconUrl = null) { zip ->
        file.copyTo(zip)
        file.delete()
        Pending.FromRepository(zip, "file:$displayName", previewOf(OrpheonPackageStore(context).manifestOf(zip), null, displayName, null, zip))
    }

    private suspend fun openDownloaded(name: String?, iconUrl: String?, download: (File) -> Pending.FromRepository) {
        reset()
        val zip = File(context.cacheDir, "orpheon-found-${UUID.randomUUID()}.zip")
        val files = listOf(zip)
        temporaryFiles = files
        _state.value = ExternalInstallState.Loading
        val checked = withContext(Dispatchers.IO) { runCatching { download(zip) } }
        // The sheet was closed or shows another extension by now.
        if (temporaryFiles !== files) {
            zip.delete()
            return
        }
        checked.onSuccess {
            pending = it
            _state.value = ExternalInstallState.Ready(it.preview)
        }.onFailure { error ->
            Log.w(TAG, "Couldn't open ${name ?: "the address"}: $error")
            _state.value = ExternalInstallState.Refused(
                name = name,
                reason = if (error is IOException) "Couldn't download the extension." else "Couldn't install extension.",
                iconUrl = iconUrl,
            )
        }
    }

    private fun previewOf(manifest: OrpheonManifest, iconUrl: String?, owner: String, page: String?, zip: File) = ExternalInstallPreview(
        id = OrpheonRuntime.PROVIDER_PREFIX + manifest.id,
        name = manifest.name,
        tagline = "",
        description = manifest.description,
        iconUrl = iconUrl,
        brandColor = null,
        version = manifest.version,
        installedVersion = OrpheonRuntime.packageForId(OrpheonRuntime.PROVIDER_PREFIX + manifest.id)?.manifest?.version,
        sizeBytes = zip.length(),
        features = featuresOf(manifest),
        sites = manifest.networkHosts,
        publisherName = manifest.author.ifBlank { owner },
        publisherKind = ExtensionPublisherKind.Unverified,
        origin = page,
    )

    private fun check(file: File, displayName: String?, temporary: MutableList<File>): ExternalInstallState {
        val catalog = catalogs.current
        val decision = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = file,
            displayName = displayName,
            catalog = catalog,
            officialKeys = catalogs.officialKeys(catalog),
            developerMode = preferences.developerMode,
            compatibilityChecker = hostProvider()?.compatibilityChecker ?: ApiCompatibilityChecker(),
        )
        return when (decision) {
            is ExternalBundleDecision.Refused -> ExternalInstallState.Refused(
                name = decision.name,
                reason = decision.reason,
                iconUrl = decision.catalogEntry?.iconUrl?.ifBlank { null } ?: iconFile(decision.iconBytes, temporary),
                brandColor = decision.catalogEntry?.brandColor,
            )
            is ExternalBundleDecision.Allowed -> {
                val iconUrl = decision.catalogEntry?.iconUrl?.ifBlank { null }
                    ?: iconFile(decision.inspection.iconBytes, temporary)
                val preview = previewOf(decision, iconUrl)
                pending = Pending.FromFile(file, decision.verified, decision.publisherId, preview)
                ExternalInstallState.Ready(preview)
            }
        }
    }

    /** Writes the icon of an opened bundle to a file the sheet can show. Returns its address. */
    private fun iconFile(bytes: ByteArray?, temporary: MutableList<File>): String? {
        if (bytes == null) return null
        val folder = File(context.cacheDir, "external-install").apply { mkdirs() }
        val file = File(folder, "icon-${UUID.randomUUID()}.png")
        return runCatching {
            file.writeBytes(bytes)
            temporary += file
            file.toURI().toString()
        }.getOrNull()
    }

    private fun previewOf(decision: ExternalLinkDecision.Allowed): ExternalInstallPreview {
        val entry = decision.entry
        return ExternalInstallPreview(
            id = entry.id,
            name = entry.name,
            tagline = entry.tagline,
            description = entry.description.ifBlank { entry.tagline },
            iconUrl = entry.iconUrl,
            brandColor = entry.brandColor,
            version = entry.version,
            installedVersion = installedVersion(entry.id),
            sizeBytes = entry.sizeBytes.takeIf { it > 0L },
            features = featuresOf(entry.features),
            sites = entry.sites,
            publisherName = decision.publisherName,
            publisherKind = decision.publisherKind.shown(),
            hostAccounts = entry.hostAccounts,
            origin = entry.origin,
        )
    }

    private fun previewOf(decision: ExternalBundleDecision.Allowed, iconUrl: String?): ExternalInstallPreview {
        val manifest = decision.inspection.manifest
        val entry = decision.catalogEntry
        return ExternalInstallPreview(
            id = manifest.id,
            name = manifest.name,
            tagline = manifest.tagline.ifBlank { entry?.tagline.orEmpty() },
            description = manifest.description.ifBlank { manifest.tagline },
            iconUrl = iconUrl,
            brandColor = entry?.brandColor,
            version = manifest.version,
            installedVersion = installedVersion(manifest.id),
            sizeBytes = decision.inspection.sizeBytes,
            features = featuresOf(manifest.capabilitiesMask()),
            sites = manifest.sites,
            publisherName = decision.publisherName,
            publisherKind = decision.publisherKind.shown(),
            hostAccounts = manifest.hostAccounts,
            origin = entry?.origin ?: manifest.origin,
        )
    }

    private fun installedVersion(id: String): String? =
        hostProvider()?.bundleRepository?.findInstalled(id)?.activeVersion

    /** Shows that the opened file could not be read. */
    fun reportFailure(name: String?, reason: String) {
        reset()
        _state.value = ExternalInstallState.Refused(
            name = name,
            reason = reason.ifBlank { "Extension file could not be read." },
        )
    }

    /** Installs what the sheet shows. */
    suspend fun confirm() {
        val action = pending ?: return
        val host = hostProvider()
        if (host == null) {
            _state.value = ExternalInstallState.Refused(name = null, reason = "Extension runtime is not ready.")
            return
        }
        when (action) {
            is Pending.FromCatalog -> installFromCatalog(action)
            is Pending.FromFile -> installFromFile(host, action)
            is Pending.FromRepository -> installFromRepository(action)
        }
    }

    private suspend fun installFromCatalog(action: Pending.FromCatalog) {
        val preview = (_state.value as? ExternalInstallState.Ready ?: return).preview
        _state.value = ExternalInstallState.Installing(preview, null)
        val problem = installer.installOrUpdate(action.entry.id, isUpdate = preview.installedVersion != null)
        if (problem == null) installed(preview) else refused(preview, problem)
    }

    private suspend fun installFromRepository(action: Pending.FromRepository) {
        _state.value = ExternalInstallState.Installing(action.preview, null)
        withContext(Dispatchers.IO) { OrpheonRuntime.install(action.zip, action.source) }.fold(
            onSuccess = { installed(action.preview) },
            onFailure = { error ->
                Log.w(TAG, "Couldn't install ${action.preview.id}: $error")
                refused(action.preview, "Couldn't install extension.")
            },
        )
    }

    private suspend fun installFromFile(host: PluginHost, action: Pending.FromFile) {
        val preview = action.preview
        if (preview.publisherKind == ExtensionPublisherKind.Unverified && !preferences.developerMode) {
            refused(preview, ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE)
            return
        }
        _state.value = ExternalInstallState.Installing(preview, null)
        val isUpdate = preview.installedVersion != null
        val enabled = !isUpdate || installer.wasEnabled(host, preview.id)
        val bundle = withContext(Dispatchers.IO) {
            runCatching {
                host.bundleRepository.installVerified(
                    bundleFile = action.file,
                    verified = action.verified,
                    publisherId = action.publisherId,
                    publisherName = preview.publisherName,
                    publisherKind = preview.publisherKind.recorded,
                )
            }
        }.getOrElse { err ->
            Log.w(TAG, "Couldn't install the opened ${preview.id}: $err")
            refused(preview, "Couldn't install extension.")
            return
        }
        installer.finish(host, bundle, isUpdate, enabled)
        installed(preview)
    }

    private fun installed(preview: ExternalInstallPreview) {
        reset()
        _state.value = ExternalInstallState.Installed(preview)
    }

    private fun refused(preview: ExternalInstallPreview, reason: String) {
        _state.value = ExternalInstallState.Refused(
            name = preview.name,
            reason = reason,
            iconUrl = preview.iconUrl,
            brandColor = preview.brandColor,
        )
    }

    /** Closes the sheet. */
    fun dismiss() {
        reset()
        _state.value = null
    }

    private fun reset() {
        pending = null
        val files = temporaryFiles
        temporaryFiles = emptyList()
        files.forEach { file -> runCatching { file.delete() } }
    }

    private sealed interface Pending {
        class FromCatalog(val entry: CatalogEntry) : Pending

        class FromFile(
            val file: File,
            val verified: BundleVerificationResult.Valid,
            val publisherId: String?,
            val preview: ExternalInstallPreview,
        ) : Pending

        class FromRepository(val zip: File, val source: String, val preview: ExternalInstallPreview) : Pending
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
    }
}
