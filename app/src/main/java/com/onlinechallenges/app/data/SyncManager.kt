package com.onlinechallenges.app.data

import com.onlinechallenges.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SyncSummary(
    val challenges: Int,
    val checkIns: Int,
    val uploadedMedia: Int,
    val warnings: List<String> = emptyList()
)

class SyncManager(
    private val repo: AppRepository,
    private val prefs: SyncPrefs
) {
    private data class RemotePrivate(
        val bundle: PrivateBundle?,
        val sha: String?,
        val decryptedText: String?,
        val decryptionFailed: Boolean = false
    )

    private val mutex = Mutex()

    suspend fun sync(): SyncSummary = mutex.withLock {
        withContext(Dispatchers.IO) {
            SyncDiagnosticLog.clear()
            SyncDiagnosticLog.event(
                "SYNC_START",
                "version=${BuildConfig.VERSION_NAME} timeoutMs=$SYNC_TIMEOUT_MS"
            )
            val config = prefs.load()
            if (!config.isConfigured) {
                SyncDiagnosticLog.event("SYNC_ERROR", "Sync is not configured")
                throw GitHubException("Синхронизация не настроена")
            }
            SyncDiagnosticLog.event(
                "SYNC_CONFIG",
                "backend=${backendName()} directToken=${config.token.isNotBlank()} " +
                    "owner=${config.owner} repo=${config.repo} branch=${config.branch}"
            )
            // Фиксируем начало цикла: всё, что опубликовано другими устройствами
            // после этого момента, будет загружено следующей синхронизацией.
            val startedAt = isoNow()
            try {
                val summary = try {
                    withTimeout(SYNC_TIMEOUT_MS) { runSyncWithConflictRetry(config) }
                } catch (_: TimeoutCancellationException) {
                    SyncDiagnosticLog.event("SYNC_TIMEOUT", "timeoutMs=$SYNC_TIMEOUT_MS")
                    throw GitHubException(SYNC_TIMEOUT_MESSAGE)
                }
                val warningText = if (summary.warnings.isEmpty()) "" else
                    " · предупреждений: ${summary.warnings.size}"
                prefs.setLastResult(
                    "Синхронизировано: ${summary.challenges} челленджей, ${summary.checkIns} отметок, " +
                        "файлов: ${summary.uploadedMedia}$warningText",
                    true,
                    startedAt
                )
                SyncDiagnosticLog.event(
                    "SYNC_SUCCESS",
                    "challenges=${summary.challenges} checkIns=${summary.checkIns} uploadedMedia=${summary.uploadedMedia} " +
                        "warnings=${summary.warnings.size}"
                )
                summary
            } catch (error: Exception) {
                SyncDiagnosticLog.event("SYNC_ERROR", SyncDiagnosticLog.describe(error))
                prefs.setLastFailure(error.message ?: "Ошибка синхронизации")
                throw error
            }
        }
    }

    private fun backendName(): String = "GitHubClient/direct"

    /**
     * При конфликте версии файла (409/422) перечитываем remote через GitHub API
     * (без CDN-кэша), заново объединяем данные с локальными и повторяем публикацию.
     */
    private suspend fun runSyncWithConflictRetry(config: GitHubConfig): SyncSummary {
        var attempt = 0
        while (true) {
            try {
                return doSync(config, forceApiReads = attempt > 0)
            } catch (conflict: GitHubConflictException) {
                if (attempt >= MAX_CONFLICT_RETRIES) throw conflict
                attempt++
                SyncDiagnosticLog.event(
                    "SYNC_CONFLICT_RETRY",
                    "attempt=$attempt forceApiReads=true"
                )
                delay(300L * attempt + kotlin.random.Random.nextLong(0L, 250L))
            }
        }
    }

    private data class RemoteData(
        val challenges: List<Challenge>,
        val profiles: List<Profile>,
        val checkIns: List<CheckIn>,
        val confirmations: List<PeerConfirmation>,
        val deletedChallengeIds: List<String>
    )

    private suspend fun doSync(config: GitHubConfig, forceApiReads: Boolean = false): SyncSummary {
        val client: RemoteStorage = SyncDiagnosticRemoteStorage(
            remoteStorageFor(config, forceApiReads = forceApiReads),
            backendName()
        )
        val cache = mutableMapOf<String, RemoteFile?>()

        SyncDiagnosticLog.event("SYNC_STEP", "1 read sync index + catalog + standings")
        val indexFile = runCatchingCancellable { client.getFile(PATH_SYNC_INDEX) }.getOrNull()
        val index = indexFile?.text?.let { SyncIndex.fromJson(it) }
        SyncDiagnosticLog.event(
            "SYNC_INDEX",
            "path=$PATH_SYNC_INDEX found=${indexFile != null} incremental=${index != null} " +
                "remoteChars=${indexFile?.text?.length ?: 0}"
        )
        val remoteCatalog = readFile(client, PATH_CATALOG, cache)
        val remoteStandings = readFile(client, PATH_STANDINGS, cache)

        val remote = if (index != null) {
            SyncDiagnosticLog.event("SYNC_STEP", "2 load incremental buckets since=${prefs.lastSync().orEmpty()}")
            loadIncremental(client, index, prefs.lastSync(), cache)
        } else {
            SyncDiagnosticLog.event("SYNC_STEP", "2 read legacy full-sync remote data")
            val remoteChallenges = readFile(client, PATH_CHALLENGES, cache)
            val remoteProfiles = readFile(client, PATH_PROFILES, cache)
            val remoteCheckIns = readFile(client, PATH_CHECKINS, cache)
            val remoteConfirmations = readFile(client, PATH_CONFIRMATIONS, cache)
            RemoteData(
                challenges = parseChallenges(remoteChallenges?.text),
                profiles = parseProfiles(remoteProfiles?.text),
                checkIns = parseCheckIns(remoteCheckIns?.text),
                confirmations = parseConfirmations(remoteConfirmations?.text),
                deletedChallengeIds = parseDeletedIds(remoteChallenges?.text)
            )
        }

        val before = repo.snapshot()
        val deletedIds = (before.deletedChallengeIds + remote.deletedChallengeIds).distinct()
        val deletedSet = deletedIds.toSet()
        val remoteActivities = parseActivities(remoteCatalog?.text)
        val remoteChallengesList = remote.challenges.filterNot { it.id in deletedSet }
        val remoteCheckInsList = remote.checkIns.filterNot { it.challengeId in deletedSet }
        val remoteConfirmationsList = remote.confirmations.filterNot { it.challengeId in deletedSet }

        val demos = before.challenges.filter { it.isDemo }
        val localPublic = before.challenges.filter {
            !it.isDemo && it.visibility == ChallengeVisibility.PUBLIC && it.id !in deletedSet
        }
        val localPrivate = before.challenges
            .filter {
                !it.isDemo && it.visibility == ChallengeVisibility.PRIVATE && it.id !in deletedSet
            }
            .associateBy { it.id }
            .toMutableMap()

        val remoteStubs = remoteChallengesList.filter { it.visibility == ChallengeVisibility.PRIVATE }
        val remoteStubIds = remoteStubs.map { it.id }.toSet()
        val remotePublic = remoteChallengesList.filter {
            it.visibility == ChallengeVisibility.PUBLIC && it.id !in remoteStubIds
        }

        val mergedPublic = mergeChallenges(
            localPublic.filterNot { it.id in localPrivate.keys },
            remotePublic
        )

        // Публичные заголовки приватных челленджей и локальные расшифрованные данные.
        for (stub in remoteStubs) {
            val existing = localPrivate[stub.id]
            localPrivate[stub.id] = when {
                existing == null -> stub.copy(isDemo = false)
                existing.privateKey.isNullOrBlank() -> existing.copy(
                    title = stub.title.ifBlank { existing.title },
                    updatedAt = maxOf(existing.updatedAt, stub.updatedAt)
                )
                stub.updatedAt > existing.updatedAt -> existing.copy(
                    title = stub.title.ifBlank { existing.title },
                    updatedAt = stub.updatedAt
                )
                else -> existing
            }
        }

        val privateIds = localPrivate.keys.toSet()
        // Публичная копия с id приватного челленджа — это старая ошибка
        // синхронизации. Её нельзя использовать для публикации отметок.
        val publicIds = mergedPublic.map { it.id }.toSet() - privateIds
        val privateCheckIns = before.checkIns
            .filter { it.challengeId in privateIds }
            .toMutableList()
        val privateConfirmations = before.confirmations
            .filter { it.challengeId in privateIds }
            .toMutableList()
        val remotePrivate = mutableMapOf<String, RemotePrivate>()

        for (challenge in localPrivate.values.toList()) {
            val key = challenge.privateKey
            if (key.isNullOrBlank()) continue
            val remoteBundle = loadPrivateBundle(client, challenge.id, key)
            remotePrivate[challenge.id] = remoteBundle
            val bundle = remoteBundle.bundle ?: continue
            val remoteChallenge = bundle.challenge.copy(
                visibility = ChallengeVisibility.PRIVATE,
                privateKey = key,
                isDemo = false
            )
            localPrivate[challenge.id] = mergePrivateChallenge(challenge, remoteChallenge)

            val mergedCheckIns = mergeCheckIns(
                privateCheckIns.filter { it.challengeId == challenge.id },
                bundle.checkIns
            )
            privateCheckIns.removeAll { it.challengeId == challenge.id }
            privateCheckIns.addAll(mergedCheckIns)

            val mergedConfirmations = mergeConfirmations(
                privateConfirmations.filter { it.challengeId == challenge.id },
                bundle.confirmations
            )
            privateConfirmations.removeAll { it.challengeId == challenge.id }
            privateConfirmations.addAll(mergedConfirmations)
        }

        // Публичные данные больше не должны содержать отметки и подтверждения
        // приватных или удалённых челленджей — даже старые версии этих файлов.
        val baseCheckIns = before.checkIns.filter {
            it.isDemo || (it.challengeId !in privateIds && it.challengeId !in deletedSet)
        }
        val baseConfirmations = before.confirmations.filter {
            it.isDemo || (it.challengeId !in privateIds && it.challengeId !in deletedSet)
        }
        val allCheckIns = mergeCheckIns(
            baseCheckIns,
            remoteCheckInsList.filter { it.challengeId in publicIds }
        ) + privateCheckIns
        val allConfirmations = mergeConfirmations(
            baseConfirmations,
            remoteConfirmationsList.filter { it.challengeId in publicIds }
        ) + privateConfirmations

        SyncDiagnosticLog.event("SYNC_STEP", "3 merge local + remote data")
        val merged = Awards.apply(
            before.copy(
                activities = mergeActivities(before.activities, remoteActivities),
                challenges = normalizeChallenges(demos + mergedPublic + localPrivate.values),
                checkIns = allCheckIns.distinctBy { it.id },
                confirmations = allConfirmations.distinctBy { it.key },
                profiles = mergeProfiles(before.profiles, remote.profiles),
                deletedChallengeIds = deletedIds
            )
        )
        SyncDiagnosticLog.event(
            "MERGE_DONE",
            "challenges=${merged.challenges.size} checkIns=${merged.checkIns.size} confirmations=${merged.confirmations.size} " +
                "profiles=${merged.profiles.size} activities=${merged.activities.size}"
        )
        repo.replaceSilently(merged)

        val privateIdsForProfiles = merged.challenges
            .filter { it.visibility == ChallengeVisibility.PRIVATE }
            .map { it.id }
            .toSet()

        val warnings = mutableListOf<String>()
        SyncDiagnosticLog.event("SYNC_STEP", "4 upload avatars + proofs + icons + private media")
        SyncDiagnosticLog.event("UPLOAD_AVATARS_START", "")
        uploadAvatars(repo, client, config, warnings)
        SyncDiagnosticLog.event("UPLOAD_AVATARS_DONE", "warnings=${warnings.size}")
        SyncDiagnosticLog.event("UPLOAD_PUBLIC_PROOFS_START", "publicChallenges=${publicIds.size}")
        uploadPublicProofs(repo, client, publicIds, warnings)
        SyncDiagnosticLog.event("UPLOAD_PUBLIC_PROOFS_DONE", "warnings=${warnings.size}")
        SyncDiagnosticLog.event("UPLOAD_ACTIVITY_ICONS_START", "")
        uploadActivityIcons(repo, client, warnings)
        SyncDiagnosticLog.event("UPLOAD_ACTIVITY_ICONS_DONE", "warnings=${warnings.size}")
        SyncDiagnosticLog.event("UPLOAD_PRIVATE_MEDIA_START", "privateChallenges=${privateIdsForProfiles.size}")
        uploadPrivateMedia(repo, client, warnings)
        SyncDiagnosticLog.event("UPLOAD_PRIVATE_MEDIA_DONE", "warnings=${warnings.size}")

        val afterUploads = repo.snapshot()
        val finalDeletedIds = afterUploads.deletedChallengeIds.distinct()
        val finalDeletedSet = finalDeletedIds.toSet()
        SyncDiagnosticLog.event("SYNC_STEP", "5 publish incremental + legacy + private + standings")
        SyncDiagnosticLog.event(
            "PUBLISH_PARTITIONS_START",
            "checkIns=${afterUploads.checkIns.size} confirmations=${afterUploads.confirmations.size} deleted=${finalDeletedIds.size}"
        )
        val indexChanged = publishPartitions(
            client,
            cache,
            indexFile,
            index,
            afterUploads,
            publicIds,
            privateIdsForProfiles + finalDeletedSet,
            finalDeletedIds
        )
        SyncDiagnosticLog.event("PUBLISH_PARTITIONS_DONE", "indexChanged=$indexChanged")

        // Старые версии приложения читают обычные JSON. Обновляем их только когда
        // изменились данные, чтобы обычная синхронизация не скачивала весь файл.
        SyncDiagnosticLog.event("LEGACY_JSON_START", "enabled=${index == null || indexChanged} indexPresent=${index != null}")
        if (index == null || indexChanged) {
            pushJson(client, PATH_CHALLENGES, challengesJson(afterUploads.challenges, finalDeletedIds), "Sync challenges", cache)
            pushJson(
                client,
                PATH_PROFILES,
                profilesJson(afterUploads.profiles, privateIdsForProfiles + finalDeletedSet),
                "Sync profiles",
                cache
            )
            pushJson(client, PATH_CHECKINS, checkInsJson(afterUploads.checkIns, publicIds), "Sync check-ins", cache)
            pushJson(
                client,
                PATH_CONFIRMATIONS,
                confirmationsJson(afterUploads.confirmations, publicIds),
                "Sync confirmations",
                cache
            )
        }
        SyncDiagnosticLog.event("LEGACY_JSON_DONE", "warnings=${warnings.size}")
        pushJson(client, PATH_CATALOG, catalogJson(afterUploads.activities), "Sync catalog", cache)

        SyncDiagnosticLog.event("PRIVATE_BUNDLES_START", "privateChallenges=${privateIdsForProfiles.size} remotePrivate=${remotePrivate.size}")
        pushPrivateBundles(client, afterUploads, remotePrivate, warnings)
        // Удалённые челленджи не должны оставаться в зашифрованных файлах.
        for (id in finalDeletedIds) {
            runCatchingCancellable { client.deleteFile(privateBundlePath(id), "Delete private challenge") }
        }
        SyncDiagnosticLog.event("PRIVATE_BUNDLES_DONE", "warnings=${warnings.size}")

        val previousStandings = remoteStandings?.text?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val standings = StandingsBuilder.build(afterUploads, config, previous = previousStandings)
        SyncDiagnosticLog.event("STANDINGS_START", "path=$PATH_STANDINGS previousPresent=${remoteStandings != null}")
        pushJson(client, PATH_STANDINGS, standings, "Sync standings", cache)
        SyncDiagnosticLog.event("STANDINGS_DONE", "warnings=${warnings.size}")

        val realChallenges = afterUploads.challenges.count { !it.isDemo }
        val realCheckIns = afterUploads.checkIns.count { !it.isDemo }
        val uploaded = countRemoteProofs(afterUploads) + afterUploads.profiles.count {
            !it.isDemo && !it.avatarRepoPath.isNullOrBlank()
        } + afterUploads.activities.count { !it.iconPath.isNullOrBlank() }
        return SyncSummary(
            challenges = realChallenges,
            checkIns = realCheckIns,
            uploadedMedia = uploaded,
            warnings = warnings
        )
    }

    private suspend fun loadIncremental(
        client: RemoteStorage,
        index: SyncIndex,
        since: String?,
        cache: MutableMap<String, RemoteFile?>
    ): RemoteData {
        val selected = index.idsPublishedAfter(since)
        SyncDiagnosticLog.event(
            "LOAD_INCREMENTAL_SELECTED",
            "since=${since.orEmpty()} selected=${SyncEntity.entries.associateWith { selected[it].orEmpty().size }}"
        )
        val buckets = mutableMapOf<SyncEntity, MutableSet<String>>()
        for (entity in SyncEntity.entries) {
            val ids = selected[entity].orEmpty()
            if (ids.isEmpty()) continue
            index.records[entity].orEmpty().forEach { ref ->
                if (ref.id in ids) {
                    buckets.getOrPut(entity) { mutableSetOf() } += ref.bucket
                }
            }
        }

        val challenges = mutableListOf<Challenge>()
        val profiles = mutableListOf<Profile>()
        val checkIns = mutableListOf<CheckIn>()
        val confirmations = mutableListOf<PeerConfirmation>()
        SyncDiagnosticLog.event(
            "LOAD_BUCKETS_SELECTED",
            "bucketCount=${buckets.values.sumOf { it.size }} entities=${buckets.keys.joinToString()}"
        )
        for ((entity, dates) in buckets) {
            val ids = selected[entity].orEmpty()
            SyncDiagnosticLog.event("LOAD_ENTITY_START", "entity=$entity buckets=${dates.size} ids=${ids.size}")
            for (date in dates) {
                val path = syncBucketPath(entity, date)
                SyncDiagnosticLog.event("LOAD_BUCKET_START", "entity=$entity bucket=$date path=$path ids=${ids.size}")
                val file = cache[path] ?: client.getFile(path).also { cache[path] = it }
                SyncDiagnosticLog.event(
                    "LOAD_BUCKET_DONE",
                    "entity=$entity path=$path found=${file != null} chars=${file?.text?.length ?: 0}"
                )
                val text = file?.text ?: continue
                for (item in parseSyncBucket(text)) {
                    if (item.id !in ids) continue
                    when (entity) {
                        SyncEntity.CHALLENGES ->
                            runCatching { Challenge.fromJson(item.data) }.getOrNull()?.let { challenges += it }
                        SyncEntity.PROFILES ->
                            runCatching { Profile.fromJson(item.data) }.getOrNull()?.let { profiles += it }
                        SyncEntity.CHECKINS ->
                            runCatching { CheckIn.fromJson(item.data) }.getOrNull()?.let { checkIns += it }
                        SyncEntity.CONFIRMATIONS ->
                            runCatching { PeerConfirmation.fromJson(item.data) }.getOrNull()?.let { confirmations += it }
                    }
                }
            }
        }
        return RemoteData(
            challenges = normalizeChallenges(challenges),
            profiles = profiles.distinctBy { it.code },
            checkIns = checkIns.distinctBy { key(it) },
            confirmations = confirmations.distinctBy { it.key },
            deletedChallengeIds = index.deletedChallengeIds
        )
    }

    private data class BucketChanges(
        val upserts: MutableMap<String, JSONObject> = mutableMapOf(),
        val removals: MutableSet<String> = mutableSetOf()
    )

    /** Публикует изменённые записи по датам и возвращает true, если индекс изменился. */
    private suspend fun publishPartitions(
        client: RemoteStorage,
        cache: MutableMap<String, RemoteFile?>,
        indexFile: RemoteFile?,
        index: SyncIndex?,
        state: AppData,
        publicChallengeIds: Set<String>,
        hiddenProfileChallengeIds: Set<String>,
        deletedIds: List<String>
    ): Boolean {
        val items = syncItems(state, publicChallengeIds, hiddenProfileChallengeIds, deletedIds.toSet())
        val oldRecords = index?.records.orEmpty()
        val changes = mutableMapOf<Pair<SyncEntity, String>, BucketChanges>()
        val publishedAt = isoNow()
        val records = mutableMapOf<SyncEntity, MutableList<SyncRecordRef>>()

        for (entity in SyncEntity.entries) {
            val desired = items[entity].orEmpty()
            val desiredIds = desired.map { it.id }.toSet()
            val oldById = oldRecords[entity].orEmpty().associateBy { it.id }
            for (old in oldRecords[entity].orEmpty()) {
                if (old.id !in desiredIds) {
                    changes.getOrPut(entity to old.bucket) { BucketChanges() }.removals += old.id
                }
            }

            val refs = mutableListOf<SyncRecordRef>()
            for (item in desired) {
                val old = oldById[item.id]
                val bucket = syncBucketFor(item.json.optString("updatedAt"))
                val fingerprint = item.fingerprint
                val ref = if (
                    old != null && old.bucket == bucket && old.fingerprint == fingerprint &&
                    old.publishedAt.isNotBlank()
                ) {
                    old
                } else {
                    if (old != null && old.bucket != bucket) {
                        changes.getOrPut(entity to old.bucket) { BucketChanges() }.removals += item.id
                    }
                    changes.getOrPut(entity to bucket) { BucketChanges() }.upserts[item.id] = item.json
                    SyncRecordRef(item.id, bucket, fingerprint, publishedAt)
                }
                refs += ref
            }
            records[entity] = refs
        }

        for ((key, change) in changes) {
            writeBucket(client, cache, key.first, key.second, change)
        }

        val newIndex = SyncIndex(
            records = records.mapValues { (_, refs) -> refs.toList() },
            deletedChallengeIds = deletedIds
        )
        val text = newIndex.toJson().toString()
        if (indexFile?.text == text) return false
        val sha = client.putText(PATH_SYNC_INDEX, text, "Sync incremental index", indexFile?.sha)
        cache[PATH_SYNC_INDEX] = RemoteFile(text, sha)
        return true
    }

    private fun syncItems(
        state: AppData,
        publicChallengeIds: Set<String>,
        hiddenProfileChallengeIds: Set<String>,
        deletedIds: Set<String>
    ): Map<SyncEntity, List<SyncItem>> = mapOf(
        SyncEntity.CHALLENGES to normalizeChallenges(state.challenges)
            .filterNot { it.isDemo }
            .filterNot { it.id in deletedIds }
            .map { SyncItem(it.id, it.toSyncJson()) },
        SyncEntity.PROFILES to state.profiles
            .filterNot { it.isDemo }
            .map { profile ->
                val publicMedals = profile.medals.filterNot { it.challengeId in hiddenProfileChallengeIds }
                if (publicMedals.size == profile.medals.size) {
                    SyncItem(profile.code, profile.toSyncJson())
                } else {
                    SyncItem(profile.code, profile.copy(medals = publicMedals).toSyncJson())
                }
            },
        SyncEntity.CHECKINS to state.checkIns
            .filterNot { it.isDemo }
            .filter { it.challengeId in publicChallengeIds }
            .distinctBy { key(it) }
            .map { SyncItem(key(it), it.toSyncJson()) },
        SyncEntity.CONFIRMATIONS to state.confirmations
            .filterNot { it.isDemo }
            .filter { it.challengeId in publicChallengeIds }
            .distinctBy { it.key }
            .map { SyncItem(it.key, it.toSyncJson()) }
    )

    private suspend fun writeBucket(
        client: RemoteStorage,
        cache: MutableMap<String, RemoteFile?>,
        entity: SyncEntity,
        bucket: String,
        change: BucketChanges
    ) {
        val path = syncBucketPath(entity, bucket)
        SyncDiagnosticLog.event(
            "WRITE_BUCKET_START",
            "entity=$entity bucket=$bucket path=$path upserts=${change.upserts.size} removals=${change.removals.size}"
        )
        val existing = cache[path] ?: client.getFile(path).also { cache[path] = it }
        val items = parseSyncBucket(existing?.text).associateBy { it.id }.toMutableMap()
        change.removals.forEach { items.remove(it) }
        change.upserts.forEach { (id, json) -> items[id] = SyncBucketItem(id, json) }
        val text = syncBucketJson(bucket, items.values.toList()).toString()
        if (existing?.text == text) {
            SyncDiagnosticLog.event("WRITE_BUCKET_SKIPPED_UNCHANGED", "entity=$entity path=$path")
            return
        }
        val sha = client.putText(path, text, "Sync ${entity.directory} $bucket", existing?.sha)
        cache[path] = RemoteFile(text, sha)
        SyncDiagnosticLog.event("WRITE_BUCKET_DONE", "entity=$entity path=$path returnedShaPresent=${sha.isNotBlank()}")
    }

    private suspend fun readFile(
        client: RemoteStorage,
        path: String,
        cache: MutableMap<String, RemoteFile?>
    ): RemoteFile? {
        val file = client.getFile(path)
        cache[path] = file
        SyncDiagnosticLog.event("READ_FILE", "path=$path found=${file != null} chars=${file?.text?.length ?: 0}")
        return file
    }

    private suspend fun pushJson(
        client: RemoteStorage,
        path: String,
        json: JSONObject,
        message: String,
        cache: MutableMap<String, RemoteFile?>
    ) {
        val text = json.toString()
        SyncDiagnosticLog.event("PUSH_JSON_START", "path=$path newChars=${text.length} message=$message")
        val old = cache[path] ?: client.getFile(path).also { cache[path] = it }
        if (old?.text == text) {
            SyncDiagnosticLog.event("PUSH_JSON_SKIPPED_UNCHANGED", "path=$path")
            return
        }
        val sha = old?.sha
        val newSha = client.putText(path, text, message, sha)
        cache[path] = RemoteFile(text, newSha)
        SyncDiagnosticLog.event("PUSH_JSON_DONE", "path=$path returnedShaPresent=${newSha.isNotBlank()}")
    }

    private suspend fun loadPrivateBundle(
        client: RemoteStorage,
        challengeId: String,
        key: String
    ): RemotePrivate {
        val remote = client.getFileBytes(privateBundlePath(challengeId))
            ?: return RemotePrivate(null, null, null)
        val text = CryptoBox.decryptText(remote.bytes, key)
            ?: return RemotePrivate(null, remote.sha, null, decryptionFailed = true)
        val bundle = PrivateBundle.fromJson(text)
            ?: return RemotePrivate(null, remote.sha, text, decryptionFailed = true)
        return RemotePrivate(bundle, remote.sha, text)
    }

    private suspend fun pushPrivateBundles(
        client: RemoteStorage,
        state: AppData,
        remote: Map<String, RemotePrivate>,
        warnings: MutableList<String>
    ) {
        for (challenge in state.challenges) {
            if (challenge.isDemo || !challenge.isPrivate) continue
            val key = challenge.privateKey ?: continue
            val known = remote[challenge.id]
            if (known?.decryptionFailed == true) {
                warnings += "Приватный челлендж «${challenge.title}»: не удалось расшифровать облачную копию"
                continue
            }
            val bundle = PrivateBundle(
                challenge = challenge.copy(isDemo = false),
                checkIns = state.checkIns.filter { it.challengeId == challenge.id },
                confirmations = state.confirmations.filter { it.challengeId == challenge.id }
            )
            val text = bundle.toJson().toString()
            if (known?.decryptedText == text) continue
            val encrypted = CryptoBox.encryptText(text, key)
            runCatchingCancellable {
                client.putFile(
                    privateBundlePath(challenge.id),
                    encrypted,
                    "Sync private challenge",
                    known?.sha
                )
            }.onFailure {
                warnings += "Приватный челлендж «${challenge.title}»: ${it.message}"
            }
        }
    }

    private suspend fun uploadAvatars(
        repo: AppRepository,
        client: RemoteStorage,
        config: GitHubConfig,
        warnings: MutableList<String>
    ) {
        val state = repo.snapshot()
        val updates = mutableMapOf<String, String>()
        for (profile in state.profiles) {
            if (profile.isDemo || !profile.avatarRepoPath.isNullOrBlank()) continue
            val file = repo.fileFor(profile.avatarLocalPath) ?: continue
            if (file.length() > 8 * 1024 * 1024) {
                warnings += "Аватар ${profile.name} больше 8 МБ"
                continue
            }
            val ext = file.extension.ifBlank { "jpg" }
            val path = "avatars/${sanitize(profile.code)}_${System.currentTimeMillis()}.$ext"
            runCatchingCancellable {
                client.putFile(path, file.readBytes(), "Add avatar for ${profile.code}")
                updates[profile.code] = path
            }.onFailure {
                warnings += "Аватар ${profile.name}: ${it.message}"
            }
        }
        if (updates.isNotEmpty()) {
            repo.updateSilently { current ->
                current.copy(profiles = current.profiles.map { profile ->
                    val path = updates[profile.code] ?: return@map profile
                    profile.copy(avatarRepoPath = path, updatedAt = isoNow())
                })
            }
        }
    }

    private suspend fun uploadActivityIcons(
        repo: AppRepository,
        client: RemoteStorage,
        warnings: MutableList<String>
    ) {
        val state = repo.snapshot()
        val updates = mutableMapOf<String, String>()
        for (activity in state.activities) {
            if (!activity.iconPath.isNullOrBlank()) continue
            val file = repo.fileFor(activity.iconLocalPath) ?: continue
            if (file.length() > 4 * 1024 * 1024) {
                warnings += "Иконка «${activity.name}» больше 4 МБ"
                continue
            }
            val ext = file.extension.ifBlank { "jpg" }
            val path = "catalog/icons/${sanitize(activity.id)}_${System.currentTimeMillis()}.$ext"
            runCatchingCancellable {
                client.putFile(path, file.readBytes(), "Update activity icon: ${activity.name}")
                updates[activity.id] = path
            }.onFailure {
                warnings += "Иконка «${activity.name}»: ${it.message}"
            }
        }
        if (updates.isNotEmpty()) {
            repo.updateSilently { current ->
                current.copy(activities = current.activities.map { activity ->
                    val path = updates[activity.id] ?: return@map activity
                    activity.copy(iconPath = path, updatedAt = isoNow())
                })
            }
        }
    }

    private suspend fun uploadPublicProofs(
        repo: AppRepository,
        client: RemoteStorage,
        publicChallengeIds: Set<String>,
        warnings: MutableList<String>
    ) {
        val state = repo.snapshot()
        val challengeNames = state.challenges.associate { it.id to it.title }
        val updates = mutableMapOf<String, MutableMap<String, Attachment>>()

        for (checkIn in state.checkIns) {
            if (checkIn.isDemo || checkIn.challengeId !in publicChallengeIds) continue
            for (result in checkIn.results) {
                for (attachment in result.attachments) {
                    if (!attachment.remotePath.isNullOrBlank()) continue
                    val local = repo.fileFor(attachment.localPath)
                    if (local == null) {
                        warnings += "Файл ${attachment.fileName} не найден на устройстве"
                        continue
                    }
                    if (local.length() > 35L * 1024 * 1024) {
                        warnings += "${attachment.fileName} больше 35 МБ — GitHub не примет файл"
                        continue
                    }
                    val safeName = sanitize(attachment.fileName.ifBlank { "proof_${System.currentTimeMillis()}.jpg" })
                    val basePath = "confirmations/${sanitize(checkIn.userCode)}/${sanitize(checkIn.challengeId)}/$safeName"
                    val path = try {
                        client.putFile(
                            basePath,
                            local.readBytes(),
                            "Add proof for ${challengeNames[checkIn.challengeId] ?: checkIn.challengeId}"
                        )
                        basePath
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // Если файл уже существует без известного sha — пробуем уникальное имя.
                        val alternative = basePath.substringBeforeLast('.') + "_" +
                            UUID.randomUUID().toString().take(8) + "." + basePath.substringAfterLast('.', "jpg")
                        runCatchingCancellable {
                            client.putFile(
                                alternative,
                                local.readBytes(),
                                "Add proof for ${challengeNames[checkIn.challengeId] ?: checkIn.challengeId}"
                            )
                            alternative
                        }.getOrElse {
                            warnings += "${attachment.fileName}: ${error.message}"
                            null
                        }
                    } ?: continue
                    val uploaded = attachment.copy(remotePath = path, uploadedAt = isoNow())
                    updates.getOrPut(checkIn.id) { mutableMapOf() }[attachment.id] = uploaded
                }
            }
        }

        if (updates.isNotEmpty()) {
            repo.updateSilently { current ->
                current.copy(checkIns = current.checkIns.map { checkIn ->
                    val byId = updates[checkIn.id] ?: return@map checkIn
                    checkIn.copy(
                        results = checkIn.results.map { result ->
                            result.copy(attachments = result.attachments.map { attachment ->
                                byId[attachment.id] ?: attachment
                            })
                        },
                        updatedAt = isoNow()
                    )
                })
            }
        }
    }

    private suspend fun uploadPrivateMedia(
        repo: AppRepository,
        client: RemoteStorage,
        warnings: MutableList<String>
    ) {
        val state = repo.snapshot()
        val privateChallenges = state.challenges
            .filter { !it.isDemo && it.isPrivate && !it.privateKey.isNullOrBlank() }
        val updates = mutableMapOf<String, MutableMap<String, Attachment>>()

        for (challenge in privateChallenges) {
            val key = challenge.privateKey ?: continue
            for (checkIn in state.checkIns.filter { it.challengeId == challenge.id }) {
                for (result in checkIn.results) {
                    for (attachment in result.attachments) {
                        if (!attachment.remotePath.isNullOrBlank()) continue
                        val local = repo.fileFor(attachment.localPath)
                        if (local == null) {
                            warnings += "Файл ${attachment.fileName} не найден на устройстве"
                            continue
                        }
                        if (local.length() > 35L * 1024 * 1024) {
                            warnings += "${attachment.fileName} больше 35 МБ — GitHub не примет файл"
                            continue
                        }
                        val path = privateMediaPath(challenge.id, attachment.id)
                        runCatchingCancellable {
                            client.putFile(
                                path,
                                CryptoBox.encryptBytes(local.readBytes(), key),
                                "Add private proof"
                            )
                            updates.getOrPut(checkIn.id) { mutableMapOf() }[attachment.id] =
                                attachment.copy(remotePath = path, uploadedAt = isoNow())
                        }.onFailure {
                            warnings += "${attachment.fileName}: ${it.message}"
                        }
                    }
                }
            }
        }

        if (updates.isNotEmpty()) {
            repo.updateSilently { current ->
                current.copy(checkIns = current.checkIns.map { checkIn ->
                    val byId = updates[checkIn.id] ?: return@map checkIn
                    checkIn.copy(
                        results = checkIn.results.map { result ->
                            result.copy(attachments = result.attachments.map { attachment ->
                                byId[attachment.id] ?: attachment
                            })
                        },
                        updatedAt = isoNow()
                    )
                })
            }
        }
    }

    private fun countRemoteProofs(data: AppData): Int = data.checkIns
        .filterNot { it.isDemo }
        .sumOf { checkIn ->
            checkIn.results.sumOf { result -> result.attachments.count { !it.remotePath.isNullOrBlank() } }
        }

    private fun parseActivities(text: String?): List<ActivityType> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            JSONObject(text).optJSONArray("activities").toList { ActivityType.fromJson(it) }
        }.getOrDefault(emptyList())

    private fun parseChallenges(text: String?): List<Challenge> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            normalizeChallenges(
                JSONObject(text).optJSONArray("challenges").toList { Challenge.fromJson(it) }
            )
        }.getOrDefault(emptyList())

    private fun parseDeletedIds(text: String?): List<String> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            JSONObject(text).optJSONArray("deletedChallengeIds").toStringList().distinct()
        }.getOrDefault(emptyList())

    private fun parseProfiles(text: String?): List<Profile> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            JSONObject(text).optJSONArray("profiles").toList { Profile.fromJson(it) }
        }.getOrDefault(emptyList())

    private fun parseCheckIns(text: String?): List<CheckIn> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            JSONObject(text).optJSONArray("checkIns").toList { CheckIn.fromJson(it) }
                .distinctBy { it.id }
        }.getOrDefault(emptyList())

    private fun parseConfirmations(text: String?): List<PeerConfirmation> =
        if (text.isNullOrBlank()) emptyList() else runCatching {
            JSONObject(text).optJSONArray("confirmations").toList { PeerConfirmation.fromJson(it) }
                .distinctBy { it.key }
        }.getOrDefault(emptyList())

    private fun catalogJson(activities: List<ActivityType>): JSONObject = JSONObject()
        .put("version", 1)
        .put("activities", JSONArray(activities.map { it.toSyncJson() }))

    private fun challengesJson(challenges: List<Challenge>, deletedIds: List<String>): JSONObject = JSONObject()
        .put("version", 1)
        .put(
            "challenges",
            JSONArray(
                normalizeChallenges(challenges)
                    .filterNot { it.isDemo }
                    .map { it.toSyncJson() }
            )
        )
        .put("deletedChallengeIds", JSONArray(deletedIds.distinct()))

    private fun profilesJson(profiles: List<Profile>, privateChallengeIds: Set<String>): JSONObject = JSONObject()
        .put("version", 1)
        .put("profiles", JSONArray(profiles.filterNot { it.isDemo }.map { profile ->
            val publicMedals = profile.medals.filterNot { it.challengeId in privateChallengeIds }
            if (publicMedals.size == profile.medals.size) {
                profile.toSyncJson()
            } else {
                profile.copy(medals = publicMedals).toSyncJson()
            }
        }))

    private fun checkInsJson(checkIns: List<CheckIn>, publicChallengeIds: Set<String>): JSONObject = JSONObject()
        .put("version", 1)
        .put("checkIns", JSONArray(
            checkIns
                .filterNot { it.isDemo }
                .filter { it.challengeId in publicChallengeIds }
                .distinctBy { it.id }
                .map { it.toSyncJson() }
        ))

    private fun confirmationsJson(
        confirmations: List<PeerConfirmation>,
        publicChallengeIds: Set<String>
    ): JSONObject = JSONObject()
        .put("version", 1)
        .put("confirmations", JSONArray(
            confirmations
                .filterNot { it.isDemo }
                .filter { it.challengeId in publicChallengeIds }
                .distinctBy { it.key }
                .map { it.toSyncJson() }
        ))

    private fun mergeChallenges(local: List<Challenge>, remote: List<Challenge>): List<Challenge> {
        val demos = local.filter { it.isDemo }
        val map = local.filterNot { it.isDemo }.associateBy { it.id }.toMutableMap()
        for (remoteChallenge in remote) {
            val localChallenge = map[remoteChallenge.id]
            map[remoteChallenge.id] = if (localChallenge == null) {
                remoteChallenge.copy(isDemo = false)
            } else {
                val base = if (remoteChallenge.updatedAt > localChallenge.updatedAt) remoteChallenge else localChallenge
                base.copy(
                    participantCodes = (localChallenge.participantCodes + remoteChallenge.participantCodes).distinct(),
                    isDemo = false
                )
            }
        }
        return demos + map.values
    }

    private fun mergePrivateChallenge(local: Challenge, remote: Challenge): Challenge {
        val localNewer = local.updatedAt >= remote.updatedAt
        val base = if (localNewer) local else remote
        return base.copy(
            visibility = ChallengeVisibility.PRIVATE,
            privateKey = local.privateKey,
            participantCodes = (local.participantCodes + remote.participantCodes).distinct(),
            isDemo = false,
            updatedAt = maxOf(local.updatedAt, remote.updatedAt)
        )
    }

    private fun mergeProfiles(local: List<Profile>, remote: List<Profile>): List<Profile> {
        val demos = local.filter { it.isDemo }.toMutableList()
        val map = local.filterNot { it.isDemo }.associateBy { it.code }.toMutableMap()
        for (remoteProfile in remote) {
            val localProfile = map[remoteProfile.code]
            val merged = if (localProfile == null) {
                remoteProfile.copy(isDemo = false)
            } else {
                val base = if (remoteProfile.updatedAt > localProfile.updatedAt) {
                    remoteProfile.copy(avatarLocalPath = localProfile.avatarLocalPath)
                } else {
                    localProfile
                }
                val medals = (localProfile.medals + remoteProfile.medals).distinctBy { it.key }
                base.copy(medals = medals, isDemo = false)
            }
            map[remoteProfile.code] = merged
        }
        return demos + map.values
    }

    private fun mergeCheckIns(local: List<CheckIn>, remote: List<CheckIn>): List<CheckIn> {
        val demos = local.filter { it.isDemo }
        val map = LinkedHashMap<String, CheckIn>()
        local.filterNot { it.isDemo }.forEach { map[key(it)] = it }
        for (remoteCheckIn in remote) {
            val localCheckIn = map[key(remoteCheckIn)]
            map[key(remoteCheckIn)] = if (localCheckIn == null) {
                remoteCheckIn.copy(isDemo = false)
            } else {
                val remoteNewer = remoteCheckIn.updatedAt > localCheckIn.updatedAt
                val base = if (remoteNewer) remoteCheckIn else localCheckIn
                val deleted = (localCheckIn.deletedAttachmentIds + remoteCheckIn.deletedAttachmentIds).distinct()
                base.copy(
                    results = mergeResults(localCheckIn.results, remoteCheckIn.results, remoteNewer, deleted.toSet()),
                    deletedAttachmentIds = deleted,
                    isDemo = false
                )
            }
        }
        return demos + map.values
    }

    private fun key(checkIn: CheckIn): String =
        "${checkIn.challengeId}|${checkIn.userCode}|${checkIn.date}"

    private fun mergeConfirmations(
        local: List<PeerConfirmation>,
        remote: List<PeerConfirmation>
    ): List<PeerConfirmation> {
        val demos = local.filter { it.isDemo }
        val map = LinkedHashMap<String, PeerConfirmation>()
        local.filterNot { it.isDemo }.forEach { map[it.key] = it }
        for (remoteConfirmation in remote) {
            val localConfirmation = map[remoteConfirmation.key]
            map[remoteConfirmation.key] = if (localConfirmation == null) {
                remoteConfirmation.copy(isDemo = false)
            } else if (remoteConfirmation.updatedAt > localConfirmation.updatedAt) {
                remoteConfirmation.copy(isDemo = false)
            } else {
                localConfirmation
            }
        }
        return demos + map.values
    }

    private fun mergeResults(
        local: List<GoalResult>,
        remote: List<GoalResult>,
        remoteIsNewer: Boolean,
        deletedAttachmentIds: Set<String> = emptySet()
    ): List<GoalResult> {
        val localByGoal = local.associateBy { it.goalId }
        val remoteByGoal = remote.associateBy { it.goalId }
        val goalIds = (localByGoal.keys + remoteByGoal.keys).toList()
        return goalIds.map { goalId ->
            val l = localByGoal[goalId]
            val r = remoteByGoal[goalId]
            when {
                l == null && r != null -> r.copy(attachments = r.attachments.filterNot { it.id in deletedAttachmentIds })
                l != null && r == null -> l.copy(attachments = l.attachments.filterNot { it.id in deletedAttachmentIds })
                l != null && r != null -> {
                    val base = if (remoteIsNewer) r else l
                    val attachments = mergeAttachments(l.attachments, r.attachments, deletedAttachmentIds)
                    base.copy(actual = if (remoteIsNewer) r.actual else l.actual, attachments = attachments)
                }
                else -> error("unreachable")
            }
        }
    }

    private fun mergeAttachments(
        local: List<Attachment>,
        remote: List<Attachment>,
        deletedAttachmentIds: Set<String> = emptySet()
    ): List<Attachment> {
        val map = LinkedHashMap<String, Attachment>()
        local.filterNot { it.id in deletedAttachmentIds }.forEach { map[it.id] = it }
        remote.filterNot { it.id in deletedAttachmentIds }.forEach { remoteAttachment ->
            val localAttachment = map[remoteAttachment.id]
            map[remoteAttachment.id] = if (localAttachment == null) {
                remoteAttachment.copy(localPath = null)
            } else {
                localAttachment.copy(
                    remotePath = localAttachment.remotePath ?: remoteAttachment.remotePath,
                    uploadedAt = localAttachment.uploadedAt ?: remoteAttachment.uploadedAt,
                    fileName = localAttachment.fileName.ifBlank { remoteAttachment.fileName },
                    mime = localAttachment.mime.ifBlank { remoteAttachment.mime },
                    sizeBytes = if (localAttachment.sizeBytes > 0) localAttachment.sizeBytes else remoteAttachment.sizeBytes
                )
            }
        }
        return map.values.toList()
    }

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }

    private fun sanitize(value: String): String =
        value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "item" }

    companion object {
        private const val MAX_CONFLICT_RETRIES = 2
        const val SYNC_TIMEOUT_MS = 60_000L
        const val SYNC_TIMEOUT_MESSAGE = "Синхронизация не завершилась за 60 секунд. Повторите позже."
        const val PATH_CATALOG = "data/catalog.json"
        const val PATH_CHALLENGES = "data/challenges.json"
        const val PATH_PROFILES = "data/profiles.json"
        const val PATH_CHECKINS = "data/checkins.json"
        const val PATH_CONFIRMATIONS = "data/confirmations.json"
        const val PATH_STANDINGS = "data/standings.json"
        const val PATH_SYNC_INDEX = "data/v2/index.json"

        fun privateBundlePath(challengeId: String): String {
            val safe = challengeId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "challenge" }
            return "data/private/$safe.enc"
        }

        fun privateMediaPath(challengeId: String, attachmentId: String): String {
            val safeChallenge = challengeId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
                .ifBlank { "challenge" }
            val safeAttachment = attachmentId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
                .ifBlank { "attachment" }
            return "data/private/$safeChallenge/media/$safeAttachment.enc"
        }
    }
}
