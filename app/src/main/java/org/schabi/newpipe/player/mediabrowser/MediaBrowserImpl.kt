package org.schabi.newpipe.player.mediabrowser

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.core.net.toUri
import androidx.media.MediaBrowserServiceCompat
import androidx.media.MediaBrowserServiceCompat.BrowserRoot.EXTRA_RECENT
import androidx.media.MediaBrowserServiceCompat.Result
import androidx.media.utils.MediaConstants
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.function.Consumer
import org.schabi.newpipe.MainActivity.DEBUG
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.database.history.model.StreamHistoryEntry
import org.schabi.newpipe.database.playlist.PlaylistLocalItem
import org.schabi.newpipe.database.playlist.PlaylistStreamEntry
import org.schabi.newpipe.database.playlist.model.PlaylistRemoteEntity
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.InfoItem.InfoType
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.local.bookmark.MergedPlaylistManager
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.local.playlist.RemotePlaylistManager
import org.schabi.newpipe.util.ExtractorHelper
import org.schabi.newpipe.util.KioskTranslator
import org.schabi.newpipe.util.ServiceHelper
import org.schabi.newpipe.util.image.ImageStrategy

/**
 * This class is used to cleanly separate the Service implementation (in
 * [org.schabi.newpipe.player.PlayerService]) and the media browser implementation (in this file).
 *
 * @param notifyChildrenChanged takes the parent id of the children that changed
 */
class MediaBrowserImpl(
    private val context: Context,
    // parentId
    private val notifyChildrenChanged: Consumer<String>
) {
    private val packageValidator = PackageValidator(context)
    private val database = NewPipeDatabase.getInstance(context)
    private var disposables = CompositeDisposable()

    init {
        // Hawash Car: Kapitel-Eintrag ein-/ausblenden, wenn sich die Kapitel ändern
        HawashChapters.onListChanged = Runnable {
            notifyChildrenChanged.accept(ID_HOME)
            notifyChildrenChanged.accept(ID_CHAPTERS)
        }
        // this will listen to changes in the bookmarks until this MediaBrowserImpl is dispose()d
        disposables.add(
            getMergedPlaylists().subscribe { notifyChildrenChanged.accept(ID_BOOKMARKS) }
        )
    }

    //region Cleanup
    fun dispose() {
        disposables.dispose()
    }
    //endregion

    //region onGetRoot
    fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): MediaBrowserServiceCompat.BrowserRoot? {
        if (DEBUG) {
            Log.d(TAG, "onGetRoot($clientPackageName, $clientUid, $rootHints)")
        }

        if (!packageValidator.isKnownCaller(clientPackageName, clientUid)) {
            // this is a caller we can't trust (see PackageValidator's rules taken from uamp)
            return null
        }
        // Hawash Car: merken, ob Android Auto verbunden ist
        HawashAuto.onClientConnected(clientPackageName)

        if (rootHints?.getBoolean(EXTRA_RECENT, false) == true) {
            // Hawash Car: Wiedergabe-Fortsetzung durch das System (Media Resumption)
            if (!HawashResume.hasSaved(context)) {
                return null
            }
            val recentExtras = Bundle()
            recentExtras.putBoolean(EXTRA_RECENT, true)
            return MediaBrowserServiceCompat.BrowserRoot(
                buildMediaId().appendPath(ID_RECENT).build().toString(),
                recentExtras
            )
        }

        val extras = Bundle()
        extras.putBoolean(
            MediaConstants.BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED,
            true
        )
        return MediaBrowserServiceCompat.BrowserRoot(ID_ROOT, extras)
    }
    //endregion

    //region onLoadChildren
    fun onLoadChildren(parentId: String, result: Result<List<MediaBrowserCompat.MediaItem>>) {
        if (DEBUG) {
            Log.d(TAG, "onLoadChildren($parentId)")
        }

        result.detach() // allows sendResult() to happen later
        disposables.add(
            onLoadChildren(parentId)
                .subscribe(
                    { result.sendResult(it) },
                    { throwable ->
                        // null indicates an error, see the docs of MediaSessionCompat.onSearch()
                        result.sendResult(null)
                        Log.e(TAG, "onLoadChildren error for parentId=$parentId: $throwable")
                    }
                )
        )
    }

    private fun onLoadChildren(parentId: String): Single<List<MediaBrowserCompat.MediaItem>> {
        try {
            val parentIdUri = parentId.toUri()
            val path = ArrayList(parentIdUri.pathSegments)

            if (path.isEmpty()) {
                // Hawash Car: ein einziger Reiter, darin die Einträge in fester Reihenfolge
                // (Android Auto zeigt höchstens 4 Reiter und keine abspielbaren Einträge als Reiter)
                return Single.just(
                    listOf(
                        createRootMediaItem(
                            ID_HOME,
                            context.resources.getString(R.string.hawash_aa_home),
                            R.drawable.ic_hawash_aa_resume
                        )
                    )
                )
            }

            when (path.removeAt(0)) {
                ID_BOOKMARKS -> {
                    if (path.isEmpty()) {
                        return populateBookmarks()
                    }
                    if (path.size == 2) {
                        val localOrRemote = path[0]
                        val playlistId = path[1].toLong()
                        if (localOrRemote == ID_LOCAL) {
                            return populateLocalPlaylist(playlistId)
                        } else if (localOrRemote == ID_REMOTE) {
                            return populateRemotePlaylist(playlistId)
                        }
                    }
                    Log.w(TAG, "Unknown playlist URI: $parentId")
                    throw parseError(parentId)
                }

                ID_HISTORY -> return populateHistory()

                ID_HOME -> return populateHome()

                ID_RECENT -> return Single.fromCallable { listOfNotNull(createResumeMediaItem()) }

                ID_FAVORITES -> return populateFavorites()

                ID_DOWNLOADS -> return populateDownloads()

                ID_CHAPTERS -> return populateChapters()

                ID_FEED -> return populateFeed()

                ID_KIOSKS -> {
                    if (path.isEmpty()) {
                        return populateKioskList()
                    }
                    if (path.size == 2) {
                        return populateKiosk(path[0].toInt(), path[1])
                    }
                    throw parseError(parentId)
                }

                else -> throw parseError(parentId)
            }
        } catch (e: ContentNotAvailableException) {
            return Single.error(e)
        }
    }

    private fun createRootMediaItem(
        mediaId: String?,
        folderName: String?,
        @DrawableRes iconResId: Int
    ): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
        builder.setMediaId(mediaId)
        builder.setTitle(folderName)
        val resources = context.resources
        builder.setIconUri(
            Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(resources.getResourcePackageName(iconResId))
                .appendPath(resources.getResourceTypeName(iconResId))
                .appendPath(resources.getResourceEntryName(iconResId))
                .build()
        )

        val extras = Bundle()
        extras.putString(
            MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE,
            context.getString(R.string.app_name)
        )
        builder.setExtras(extras)
        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        )
    }

    private fun createPlaylistMediaItem(playlist: PlaylistLocalItem): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
        builder
            .setMediaId(createMediaIdForInfoItem(playlist is PlaylistRemoteEntity, playlist.uid))
            .setTitle(playlist.orderingName)
            .setIconUri(imageUriOrNullIfDisabled(playlist.thumbnailUrl))

        val extras = Bundle()
        extras.putString(
            MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE,
            context.resources.getString(R.string.tab_bookmarks)
        )
        builder.setExtras(extras)
        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        )
    }

    private fun createInfoItemMediaItem(item: InfoItem): MediaBrowserCompat.MediaItem? {
        val builder = MediaDescriptionCompat.Builder()
        builder.setMediaId(createMediaIdForInfoItem(item))
            .setTitle(item.name)

        when (item.infoType) {
            InfoType.STREAM -> builder.setSubtitle((item as StreamInfoItem).uploaderName)
            InfoType.PLAYLIST -> builder.setSubtitle((item as PlaylistInfoItem).uploaderName)
            InfoType.CHANNEL -> builder.setSubtitle((item as ChannelInfoItem).description)
            else -> return null
        }

        ImageStrategy.choosePreferredImage(item.thumbnails)?.let {
            builder.setIconUri(imageUriOrNullIfDisabled(it))
        }

        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    private fun buildMediaId(): Uri.Builder {
        return Uri.Builder().authority(ID_AUTHORITY)
    }

    private fun buildPlaylistMediaId(playlistType: String?): Uri.Builder {
        return buildMediaId()
            .appendPath(ID_BOOKMARKS)
            .appendPath(playlistType)
    }

    private fun buildLocalPlaylistItemMediaId(isRemote: Boolean, playlistId: Long): Uri.Builder {
        return buildPlaylistMediaId(if (isRemote) ID_REMOTE else ID_LOCAL)
            .appendPath(playlistId.toString())
    }

    private fun buildInfoItemMediaId(item: InfoItem): Uri.Builder {
        return buildMediaId()
            .appendPath(ID_INFO_ITEM)
            .appendPath(infoItemTypeToString(item.infoType))
            .appendPath(item.serviceId.toString())
            .appendQueryParameter(ID_URL, item.url)
    }

    private fun createMediaIdForInfoItem(isRemote: Boolean, playlistId: Long): String {
        return buildLocalPlaylistItemMediaId(isRemote, playlistId)
            .build().toString()
    }

    private fun createLocalPlaylistStreamMediaItem(
        playlistId: Long,
        item: PlaylistStreamEntry,
        index: Int
    ): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
        builder.setMediaId(createMediaIdForPlaylistIndex(false, playlistId, index))
            .setTitle(item.streamEntity.title)
            .setSubtitle(item.streamEntity.uploader)
            .setIconUri(imageUriOrNullIfDisabled(item.streamEntity.thumbnailUrl))

        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    private fun createRemotePlaylistStreamMediaItem(
        playlistId: Long,
        item: StreamInfoItem,
        index: Int
    ): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
        builder.setMediaId(createMediaIdForPlaylistIndex(true, playlistId, index))
            .setTitle(item.name)
            .setSubtitle(item.uploaderName)

        ImageStrategy.choosePreferredImage(item.thumbnails)?.let {
            builder.setIconUri(imageUriOrNullIfDisabled(it))
        }

        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    private fun createMediaIdForPlaylistIndex(
        isRemote: Boolean,
        playlistId: Long,
        index: Int
    ): String {
        return buildLocalPlaylistItemMediaId(isRemote, playlistId)
            .appendPath(index.toString())
            .build().toString()
    }

    private fun createMediaIdForInfoItem(item: InfoItem): String {
        return buildInfoItemMediaId(item).build().toString()
    }

    private fun populateHistory(): Single<List<MediaBrowserCompat.MediaItem>> {
        val history = database.streamHistoryDAO().history.firstOrError()
        return history.map { items ->
            items.map { this.createHistoryMediaItem(it) }
        }
    }

    private fun createHistoryMediaItem(streamHistoryEntry: StreamHistoryEntry): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
        val mediaId = buildMediaId()
            .appendPath(ID_HISTORY)
            .appendPath(streamHistoryEntry.streamId.toString())
            .build().toString()
        builder.setMediaId(mediaId)
            .setTitle(streamHistoryEntry.streamEntity.title)
            .setSubtitle(streamHistoryEntry.streamEntity.uploader)
            .setIconUri(imageUriOrNullIfDisabled(streamHistoryEntry.streamEntity.thumbnailUrl))

        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    //region Hawash Car: Hauptmenü
    private fun populateHome(): Single<List<MediaBrowserCompat.MediaItem>> {
        return Single.fromCallable {
            listOfNotNull(
                createResumeMediaItem(),
                // nur sichtbar, wenn der aktuelle Titel Kapitel hat
                if (HawashChapters.has()) {
                    createRootMediaItem(
                        ID_CHAPTERS,
                        context.getString(R.string.hawash_aa_chapters),
                        R.drawable.ic_hawash_aa_chapters
                    )
                } else {
                    null
                },
                createRootMediaItem(
                    ID_FAVORITES,
                    context.getString(R.string.hawash_aa_favorites),
                    R.drawable.ic_hawash_aa_fav
                ),
                createRootMediaItem(
                    ID_FEED,
                    context.getString(R.string.hawash_aa_feed),
                    R.drawable.ic_hawash_aa_feed
                ),
                createRootMediaItem(
                    ID_KIOSKS,
                    context.getString(R.string.hawash_aa_trends),
                    R.drawable.ic_hawash_aa_trends
                ),
                createRootMediaItem(
                    ID_BOOKMARKS,
                    context.getString(R.string.hawash_aa_playlists),
                    R.drawable.ic_hawash_aa_playlists
                ),
                createRootMediaItem(
                    ID_HISTORY,
                    context.getString(R.string.hawash_aa_history),
                    R.drawable.ic_hawash_aa_history
                ),
                createRootMediaItem(
                    ID_DOWNLOADS,
                    context.getString(R.string.hawash_aa_downloads),
                    R.drawable.ic_hawash_aa_downloads
                )
            )
        }.subscribeOn(Schedulers.io())
    }

    /** "Weiterhören": abspielbarer Eintrag mit dem zuletzt gespielten Titel. */
    private fun createResumeMediaItem(): MediaBrowserCompat.MediaItem? {
        val current = HawashResume.current(context)
        val builder = MediaDescriptionCompat.Builder()
            .setMediaId(buildMediaId().appendPath(ID_RESUME).build().toString())
            .setTitle(context.getString(R.string.hawash_aa_resume))
            .setSubtitle(current?.name ?: context.getString(R.string.hawash_aa_history))
        val thumb = current?.let { ImageStrategy.choosePreferredImage(it.thumbnails) }
        if (thumb != null) {
            builder.setIconUri(imageUriOrNullIfDisabled(thumb))
        } else {
            val res = context.resources
            val icon = R.drawable.ic_hawash_aa_resume
            builder.setIconUri(
                Uri.Builder()
                    .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                    .authority(res.getResourcePackageName(icon))
                    .appendPath(res.getResourceTypeName(icon))
                    .appendPath(res.getResourceEntryName(icon))
                    .build()
            )
        }
        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    /** Lokale Playlists mit "★" am Anfang – sonst die ersten 3 lokalen Playlists. */
    private fun populateFavorites(): Single<List<MediaBrowserCompat.MediaItem>> {
        return getMergedPlaylists().firstOrError()
            .map { all ->
                val local = all.filter { it !is PlaylistRemoteEntity }
                val starred = local.filter { (it.orderingName ?: "").trimStart().startsWith("★") }
                (starred.ifEmpty { local.take(3) }).map { createPlaylistMediaItem(it) }
            }
            .onErrorReturn { e ->
                Log.e(TAG, "Favoriten konnten nicht geladen werden: $e")
                emptyList()
            }
    }

    /** Kapitel des laufenden Titels: Antippen springt an die Startzeit. */
    private fun populateChapters(): Single<List<MediaBrowserCompat.MediaItem>> {
        return Single.fromCallable {
            HawashChapters.list().map { chapter ->
                val description = MediaDescriptionCompat.Builder()
                    .setMediaId(
                        buildMediaId().appendPath(ID_CHAPTERS).appendPath(chapter.startMs.toString())
                            .build().toString()
                    )
                    .setTitle(chapter.title)
                    .setSubtitle(HawashChapters.formatTime(chapter.startMs))
                    .build()
                MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
            }
        }
    }

    private fun populateDownloads(): Single<List<MediaBrowserCompat.MediaItem>> {
        return Single.fromCallable {
            HawashLocal.downloads(context).mapIndexed { index, item ->
                val description = MediaDescriptionCompat.Builder()
                    .setMediaId(
                        buildMediaId().appendPath(ID_DOWNLOADS).appendPath(index.toString())
                            .build().toString()
                    )
                    .setTitle(item.name)
                    .setSubtitle(item.uploaderName)
                    .build()
                MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
            }
        }
            .subscribeOn(Schedulers.io())
            .onErrorReturn { emptyList() }
    }
    //endregion

    //region Hawash Car: Abos und Trends
    private fun populateFeed(): Single<List<MediaBrowserCompat.MediaItem>> {
        // älter als 1 Stunde? → einmal im Hintergrund aktualisieren, dann Liste neu laden
        HawashWork.refreshFeedIfStale(context) { notifyChildrenChanged.accept(ID_FEED) }
        return database.feedDAO()
            .getStreams(FeedGroupEntity.GROUP_ALL_ID, true, true, null)
            .defaultIfEmpty(emptyList())
            .map { streams ->
                streams
                    .map { it.stream }
                    .sortedWith(
                        compareByDescending<org.schabi.newpipe.database.stream.model.StreamEntity> {
                            it.uploadDate
                        }
                    )
                    .take(FEED_LIMIT)
                    .mapNotNull { createInfoItemMediaItem(it.toStreamInfoItem()) }
            }
            .subscribeOn(Schedulers.io())
            // kein Absturz und keine Fehlermeldung im Auto: im Zweifel leere Liste
            .onErrorReturn { e ->
                Log.e(TAG, "Feed konnte nicht geladen werden: $e")
                emptyList()
            }
    }

    private fun populateKioskList(): Single<List<MediaBrowserCompat.MediaItem>> {
        return Single.fromCallable {
            val service = ServiceList.YouTube
            service.kioskList.availableKiosks.map { kioskId ->
                val builder = MediaDescriptionCompat.Builder()
                    .setMediaId(
                        buildMediaId()
                            .appendPath(ID_KIOSKS)
                            .appendPath(service.serviceId.toString())
                            .appendPath(kioskId)
                            .build().toString()
                    )
                    .setTitle(KioskTranslator.getTranslatedKioskName(kioskId, context))
                MediaBrowserCompat.MediaItem(
                    builder.build(),
                    MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
                )
            }
        }
            .subscribeOn(Schedulers.io())
            .onErrorReturn { e ->
                Log.e(TAG, "Trends konnten nicht geladen werden: $e")
                emptyList()
            }
    }

    private fun populateKiosk(serviceId: Int, kioskId: String): Single<List<MediaBrowserCompat.MediaItem>> {
        return Single.fromCallable {
            NewPipe.getService(serviceId).kioskList
                .getListLinkHandlerFactoryByType(kioskId)
                .fromId(kioskId).url
        }
            .flatMap { url -> ExtractorHelper.getKioskInfo(serviceId, url, false) }
            // Fehler zu einzelnen Einträgen ignorieren – im Auto lassen sie sich nicht anzeigen
            .map { info -> info.relatedItems.mapNotNull(this::createInfoItemMediaItem) }
            .subscribeOn(Schedulers.io())
            .onErrorReturn { e ->
                Log.e(TAG, "Kiosk $kioskId konnte nicht geladen werden: $e")
                emptyList()
            }
    }
    //endregion

    private fun getMergedPlaylists(): Flowable<MutableList<PlaylistLocalItem>> {
        return MergedPlaylistManager.getMergedOrderedPlaylists(
            LocalPlaylistManager(database),
            RemotePlaylistManager(database)
        )
    }

    private fun populateBookmarks(): Single<List<MediaBrowserCompat.MediaItem>> {
        val playlists = getMergedPlaylists().firstOrError()
        return playlists.map { playlist ->
            playlist.map { this.createPlaylistMediaItem(it) }
        }
    }

    private fun populateLocalPlaylist(playlistId: Long): Single<List<MediaBrowserCompat.MediaItem>> {
        val playlist = LocalPlaylistManager(database).getPlaylistStreams(playlistId).firstOrError()
        return playlist.map { items ->
            items.mapIndexed { index, item ->
                createLocalPlaylistStreamMediaItem(playlistId, item, index)
            }
        }
    }

    private fun populateRemotePlaylist(playlistId: Long): Single<List<MediaBrowserCompat.MediaItem>> {
        return RemotePlaylistManager(database).getPlaylist(playlistId).firstOrError()
            .flatMap { ExtractorHelper.getPlaylistInfo(it.serviceId, it.url, false) }
            .map {
                // ignore it.errors, i.e. ignore errors about specific items, since there would
                // be no way to show the error properly in Android Auto anyway
                it.relatedItems.mapIndexed { index, item ->
                    createRemotePlaylistStreamMediaItem(playlistId, item, index)
                }
            }
    }
    //endregion

    //region Search
    fun onSearch(
        query: String,
        result: Result<List<MediaBrowserCompat.MediaItem>>
    ) {
        if (DEBUG) {
            Log.d(TAG, "onSearch($query)")
        }

        result.detach() // allows sendResult() to happen later
        disposables.add(
            searchMusicBySongTitle(query)
                // ignore it.errors, i.e. ignore errors about specific items, since there would
                // be no way to show the error properly in Android Auto anyway
                .map { it.relatedItems.mapNotNull(this::createInfoItemMediaItem) }
                .subscribeOn(Schedulers.io())
                .subscribe(
                    { result.sendResult(it) },
                    { throwable ->
                        // null indicates an error, see the docs of MediaSessionCompat.onSearch()
                        result.sendResult(null)
                        Log.e(TAG, "Search error for query=\"$query\": $throwable")
                    }
                )
        )
    }

    private fun searchMusicBySongTitle(query: String?): Single<SearchInfo> {
        val serviceId = ServiceHelper.getSelectedServiceId(context)
        return ExtractorHelper.searchFor(serviceId, query, listOf(), "")
    }
    //endregion

    companion object {
        private val TAG: String = MediaBrowserImpl::class.java.getSimpleName()
        private const val FEED_LIMIT = 50

        fun imageUriOrNullIfDisabled(url: String?): Uri? {
            return if (ImageStrategy.shouldLoadImages()) {
                url?.toUri()
            } else {
                null
            }
        }
    }
}
