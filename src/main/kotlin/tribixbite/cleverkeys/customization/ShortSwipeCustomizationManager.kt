package tribixbite.cleverkeys.customization

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Manages custom short swipe mappings with JSON persistence.
 * Provides thread-safe CRUD operations and O(1) lookup for gesture handling.
 *
 * Uses device-protected storage for direct boot compatibility.
 */
class ShortSwipeCustomizationManager private constructor(private val context: Context) {

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    /** Fast lookup map: "keyCode:direction" -> ShortSwipeMapping */
    private val mappingCache = ConcurrentHashMap<String, ShortSwipeMapping>()

    /**
     * Per-key index derived from [mappingCache]: `keyCode` (lowercased) -> (direction -> mapping).
     *
     * Read once per key per frame from the render thread ([Keyboard2View.onDraw] ->
     * `drawCustomMappings` -> [getMappingsForKey]). Previously [getMappingsForKey] did a full
     * `mappingCache.values.filter{}.associateBy{}` scan + two allocations on every read; this
     * pre-computed index makes the read an O(1), zero-allocation lookup (R2, ui-layer audit).
     *
     * Published via `@Volatile` reference-swap of an immutable snapshot. Mutations are rare and
     * always serialized under [fileMutex] (they rebuild + replace this whole reference in
     * [rebuildByKeyIndex]); reads are frequent and lock-free — they just observe the latest
     * fully-built immutable map. The inner maps are immutable snapshots too, so a per-frame reader
     * never sees a partially-populated key.
     */
    @Volatile
    private var byKeyIndex: Map<String, Map<SwipeDirection, ShortSwipeMapping>> = emptyMap()

    /**
     * Rebuild [byKeyIndex] from the current [mappingCache] contents and publish it atomically.
     *
     * MUST be called while holding [fileMutex] (all callers already do) so the rebuild reads a
     * quiescent [mappingCache]. The result is an immutable snapshot assigned to the `@Volatile`
     * field in a single reference write — a concurrent reader sees either the old or the new map,
     * never a half-built one.
     */
    private fun rebuildByKeyIndex() {
        byKeyIndex = buildByKeyIndex(mappingCache.values)
    }

    /** Mutex for file operations */
    private val fileMutex = Mutex()

    /** Observable state for UI updates */
    private val _mappingsFlow = MutableStateFlow<List<ShortSwipeMapping>>(emptyList())
    val mappingsFlow: StateFlow<List<ShortSwipeMapping>> = _mappingsFlow.asStateFlow()

    /**
     * Called after every persisted change, on the saving (IO) thread. For Views that draw the
     * mappings and have no coroutine scope (Keyboard2View): without it, "Reset all" left the
     * customization screen's keyboard drawing the deleted labels until it was rebuilt
     * (Saga 2026-10-21). Listeners must hop to their own thread themselves.
     */
    private val changeListeners = CopyOnWriteArraySet<() -> Unit>()

    fun addChangeListener(listener: () -> Unit) {
        changeListeners += listener
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners -= listener
    }

    /** Whether data has been loaded */
    private var isLoaded = false

    /**
     * Stored entries this version cannot use (audit 2026-12-24 M-43). They are written back on
     * every save, so one damaged entry is neither the loss of the others nor lost itself; a new
     * mapping for the same key and direction takes its place. Guarded by [fileMutex].
     */
    private var unusable: List<StoredShortSwipes.Unusable> = emptyList()

    /** The stored file could not be read whole: copy it aside before the first save replaces it. */
    private var setAsideBeforeSave = false

    /**
     * Get the customizations file path using device-protected storage for direct boot compatibility.
     */
    private fun getCustomizationsFile(): File {
        val storageContext = if (Build.VERSION.SDK_INT >= 24) {
            context.createDeviceProtectedStorageContext()
        } else {
            context
        }
        return File(storageContext.filesDir, FILE_NAME)
    }

    /**
     * Load mappings from disk. Should be called once during initialization.
     * Thread-safe and idempotent.
     */
    suspend fun loadMappings() {
        if (isLoaded) return

        fileMutex.withLock { ensureLoadedLocked() }
    }

    /**
     * Read the stored mappings unless that has happened. Caller MUST hold [fileMutex].
     *
     * Every mutator calls it first: its save rewrites the whole file, so a change made before the
     * initial load would replace the stored mappings with itself.
     */
    private suspend fun ensureLoadedLocked() {
        if (isLoaded) return
        withContext(Dispatchers.IO) {
            try {
                val file = getCustomizationsFile()
                if (file.exists()) {
                    val stored = StoredShortSwipes.parse(file.readText())
                    unusable = stored.unusable
                    setAsideBeforeSave = !stored.complete
                    mappingCache.clear()
                    stored.mappings.forEach { mapping -> mappingCache[mapping.toStorageKey()] = mapping }
                    rebuildByKeyIndex()
                    _mappingsFlow.value = stored.mappings
                    Log.i(TAG, "Loaded ${stored.mappings.size} custom short swipe mappings")
                    if (stored.unusable.isNotEmpty() || !stored.complete) {
                        Log.w(TAG, "Stored short swipes partly unreadable: ${stored.unusable.size} entries kept as they are, whole file readable=${stored.complete}")
                    }
                } else {
                    Log.i(TAG, "No custom short swipe mappings file found, using defaults")
                }
            } catch (e: Exception) {
                // Not read at all (an I/O error): what is there must survive the next save.
                setAsideBeforeSave = true
                Log.e(TAG, "Failed to load custom mappings", e)
            }
        }
        isLoaded = true
    }

    /**
     * Save current mappings to disk. Caller MUST hold [fileMutex].
     *
     * All mutators acquire the mutex around their cache mutation + this save so that
     * compound operations serialize with [loadMappings]'s clear+repopulate. Previously
     * mutations updated the cache OUTSIDE the lock: a mapping saved while the IME's
     * init-time load was in flight could be erased by the load's clear() and the loss
     * then persisted -- reproduced by PointersGestureRoutingTest.customMapping_
     * beatsWordCandidate (now customMapping_beatsAStraightWordCandidate_notAWordShapedOne)
     * under full-suite IO load.
     */
    private suspend fun saveMappingsLocked() {
        // Refresh the per-key render index from the just-mutated cache BEFORE persisting, so the
        // in-memory lookup used by onDraw stays consistent even if the file write below throws.
        // All mutators route through here under [fileMutex], so this is the single maintenance
        // point for the add/remove/clear/import paths (loadMappings rebuilds separately).
        rebuildByKeyIndex()
        withContext(Dispatchers.IO) {
            try {
                val file = getCustomizationsFile()
                val mappingList = mappingCache.values.toList()
                val customizations = ShortSwipeCustomizations.fromMappingList(mappingList)

                if (setAsideBeforeSave) {
                    setAside(file)
                    setAsideBeforeSave = false
                }
                unusable = unusable.filter { !mappingCache.containsKey(it.storageKey) }
                writeAtomically(file, gson.toJson(StoredShortSwipes.withUnusable(gson.toJsonTree(customizations), unusable)))

                _mappingsFlow.value = mappingList
                changeListeners.forEach { it() }
                Log.i(TAG, "Saved ${mappingList.size} custom short swipe mappings")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save custom mappings", e)
            }
        }
    }

    /** Keep a copy of the unreadable [file] beside it, under a name no earlier copy has. */
    private fun setAside(file: File) {
        if (!file.exists()) return
        val copy = generateSequence(1) { it + 1 }
            .map { n -> File(file.parentFile, "$FILE_NAME.corrupt" + if (n == 1) "" else "-$n") }
            .first { !it.exists() }
        file.copyTo(copy)
        Log.w(TAG, "The short swipe file could not be read whole; kept as ${copy.name}")
    }

    /** Replace [file] with [text] in one step: a process killed mid-write leaves the old file. */
    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Could not replace ${file.name}")
        }
    }

    // ========== CRUD Operations ==========

    /**
     * Get a custom mapping for a specific key and direction.
     * O(1) lookup time.
     *
     * @param keyCode The key identifier (e.g., "a", "space")
     * @param direction The swipe direction
     * @return The custom mapping, or null if none exists
     */
    fun getMapping(keyCode: String, direction: SwipeDirection): ShortSwipeMapping? {
        val key = "${ShortSwipeKeyCodes.canonical(keyCode)}:${direction.name}"
        return mappingCache[key]
    }

    /**
     * Get all mappings for a specific key.
     *
     * O(1), zero-allocation lookup against the pre-computed [byKeyIndex] (rebuilt on mutation).
     * Called per key per frame from [Keyboard2View]'s `onDraw`, so it must not allocate. Returns
     * the shared immutable inner map (or [emptyMap] when the key has no custom mappings); callers
     * must treat the result as read-only.
     *
     * @param keyCode The key identifier
     * @return Map of direction to mapping (immutable; empty when none)
     */
    fun getMappingsForKey(keyCode: String): Map<SwipeDirection, ShortSwipeMapping> {
        return byKeyIndex[ShortSwipeKeyCodes.canonical(keyCode)] ?: emptyMap()
    }

    /**
     * Get all custom mappings.
     */
    fun getAllMappings(): List<ShortSwipeMapping> {
        return mappingCache.values.toList()
    }

    /**
     * Set or update a custom mapping.
     *
     * @param mapping The mapping to save
     */
    suspend fun setMapping(mapping: ShortSwipeMapping) {
        // Stored under the RUNTIME key code (ShortSwipeKeyCodes): "\n" from the customization
        // screen's text capture is Enter's glyph, "A" is "a" — else the keyboard never drew it.
        val stored = mapping.withCanonicalKeyCode()
        fileMutex.withLock {
            ensureLoadedLocked()
            mappingCache[stored.toStorageKey()] = stored
            saveMappingsLocked()
        }
    }

    /**
     * Remove a custom mapping.
     *
     * @param keyCode The key identifier
     * @param direction The swipe direction
     * @return true if mapping existed and was removed
     */
    suspend fun removeMapping(keyCode: String, direction: SwipeDirection): Boolean {
        fileMutex.withLock {
            ensureLoadedLocked()
            val key = "${ShortSwipeKeyCodes.canonical(keyCode)}:${direction.name}"
            val removed = mappingCache.remove(key) != null
            if (removed) {
                saveMappingsLocked()
            }
            return removed
        }
    }

    /**
     * Remove all mappings for a specific key.
     *
     * @param keyCode The key identifier
     * @return Number of mappings removed
     */
    suspend fun removeMappingsForKey(keyCode: String): Int {
        fileMutex.withLock {
            ensureLoadedLocked()
            val normalizedKey = ShortSwipeKeyCodes.canonical(keyCode)
            val toRemove = mappingCache.keys.filter { it.startsWith("$normalizedKey:") }
            toRemove.forEach { mappingCache.remove(it) }

            if (toRemove.isNotEmpty()) {
                saveMappingsLocked()
            }
            return toRemove.size
        }
    }

    /**
     * Reset all custom mappings, and the stored entries this version cannot use with them.
     * Returns the mappings that were removed, so the screen can offer Undo
     * ([restoreAfterReset]). Layout subkeys and modified layout copies are not touched.
     */
    suspend fun resetAll(): List<ShortSwipeMapping> {
        val removed = fileMutex.withLock {
            ensureLoadedLocked()
            val snapshot = mappingCache.values.toList()
            mappingCache.clear()
            unusable = emptyList()
            saveMappingsLocked()
            snapshot
        }
        Log.i(TAG, "Reset all custom short swipe mappings (${removed.size})")
        return removed
    }

    /**
     * Undo of [resetAll]: puts [removed] back, except where a mapping made since the reset holds
     * the same key and direction ([restorableAfterReset]). Returns how many came back.
     */
    suspend fun restoreAfterReset(removed: List<ShortSwipeMapping>): Int {
        val restored = fileMutex.withLock {
            ensureLoadedLocked()
            val back = restorableAfterReset(mappingCache.keys.toSet(), removed)
            back.forEach { mappingCache[it.toStorageKey()] = it }
            if (back.isNotEmpty()) saveMappingsLocked()
            back.size
        }
        Log.i(TAG, "Restored $restored short swipe mappings after Reset All")
        return restored
    }

    // ========== Export/Import ==========

    /**
     * Export mappings to JSON string for backup.
     */
    fun exportToJson(): String {
        val mappingList = mappingCache.values.toList()
        val customizations = ShortSwipeCustomizations.fromMappingList(mappingList)
        return gson.toJson(customizations)
    }

    /**
     * Import mappings from JSON string.
     *
     * @param json The JSON string to import
     * @param merge If true, merge with existing mappings — on a key+direction collision
     *   the IMPORTED mapping wins, non-colliding existing mappings survive (G-3,
     *   maintainer decision 2026-09-08; collisions are surfaced beforehand as `changed`
     *   rows in the import-preview diff). If false, replace all.
     * @return Number of mappings imported
     */
    suspend fun importFromJson(json: String, merge: Boolean = false): Int {
        return try {
            // Parse outside the lock; mutate + persist inside it so the import can't
            // interleave with loadMappings' clear+repopulate or other mutators.
            // Entry by entry: one the importer cannot use does not cost the file's others (M-43).
            val mappingList = StoredShortSwipes.parse(json).mappings

            // G-2 (comprehensive audit 2026-09-06): an import that parses to ZERO mappings
            // must not touch the existing set. REPLACE used to clear FIRST and only then
            // discover the payload was empty/unparseable — destroying the user's
            // customizations for an import that delivered nothing. Clearing everything is
            // an explicit resetAll() action, never an import side effect.
            if (mappingList.isEmpty()) {
                Log.w(TAG, "Import parsed 0 mappings — existing customizations left untouched")
                return 0
            }

            fileMutex.withLock {
                ensureLoadedLocked()
                if (!merge) {
                    mappingCache.clear()
                }
                mappingList.forEach { mapping ->
                    // G-3 (decided 2026-09-08): unconditional put — in merge mode an
                    // imported mapping WINS a key+direction collision with a local one.
                    mappingCache[mapping.toStorageKey()] = mapping
                }
                saveMappingsLocked()
            }
            Log.i(TAG, "Imported ${mappingList.size} mappings (merge=$merge)")
            mappingList.size
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import mappings from JSON", e)
            0
        }
    }

    /**
     * Put back an [exportToJson] snapshot exactly — unlike [importFromJson], an EMPTY snapshot
     * clears the mappings, because the snapshot is the user's own earlier state (a full restore
     * rolling back after a later section failed; review 2026-11-14 M6).
     */
    suspend fun restoreFromJson(json: String) {
        val customizations = gson.fromJson(json, ShortSwipeCustomizations::class.java)
        importFromMappings(customizations?.toMappingList().orEmpty(), merge = false)
    }

    /**
     * Import mappings from a list of ShortSwipeMapping objects.
     *
     * @param mappings The list of mappings to import
     * @param merge If true, merge with existing mappings — imported mappings win
     *   key+direction collisions, non-colliding existing mappings survive (G-3, same
     *   semantics as [importFromJson]). If false, replace all.
     * @return Number of mappings imported
     */
    suspend fun importFromMappings(mappings: List<ShortSwipeMapping>, merge: Boolean = false): Int {
        return try {
            fileMutex.withLock {
                ensureLoadedLocked()
                if (!merge) {
                    mappingCache.clear()
                }
                mappings.forEach { mapping ->
                    val stored = mapping.withCanonicalKeyCode()
                    mappingCache[stored.toStorageKey()] = stored
                }
                saveMappingsLocked()
            }
            Log.i(TAG, "Imported ${mappings.size} mappings from list (merge=$merge)")
            mappings.size
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import mappings from list", e)
            0
        }
    }

    // ========== Statistics ==========

    /**
     * Get the number of custom mappings.
     */
    val mappingCount: Int
        get() = mappingCache.size

    /**
     * Get the number of keys with custom mappings.
     */
    val customizedKeyCount: Int
        get() = mappingCache.values.map { it.keyCode }.toSet().size

    /**
     * Check if any custom mappings exist.
     */
    val hasCustomMappings: Boolean
        get() = mappingCache.isNotEmpty()

    companion object {
        private const val TAG = "ShortSwipeCustomMgr"
        private const val FILE_NAME = "short_swipe_customizations.json"

        /**
         * Whether a key whose main value's string is [keyCode] can carry custom mappings: non-empty
         * and at most 4 characters (longer strings are special keys' names). Shared by the draw
         * overlay in `Keyboard2View` and the subkey popover, so a slot the popover lets the user
         * assign is always one the keyboard will draw.
         */
        /**
         * The mappings Undo puts back after "Reset All" removed [removed]: each one stored under
         * its runtime key code ([ShortSwipeMapping.withCanonicalKeyCode]), except where a mapping
         * made since the reset already holds that key and direction ([currentKeys] are storage
         * keys) — Undo never overwrites a newer choice. Pure (`ShortSwipeResetUndoTest`).
         */
        @JvmStatic
        fun restorableAfterReset(currentKeys: Set<String>, removed: Collection<ShortSwipeMapping>): List<ShortSwipeMapping> {
            val taken = HashSet(currentKeys)
            return removed.map { it.withCanonicalKeyCode() }.filter { taken.add(it.toStorageKey()) }
        }

        @JvmStatic
        fun isMappableKeyCode(keyCode: String): Boolean = keyCode.isNotEmpty() && keyCode.length <= 4

        /**
         * Build the per-key render index from a set of mappings.
         *
         * Pure (no Android/IO deps) so it is unit-testable and reused by [rebuildByKeyIndex].
         *
         * Semantics are byte-for-byte equivalent to the former per-frame lookup
         * `values.filter { it.keyCode == normalizedKey }.associateBy { it.direction }`:
         *  - grouped by the mapping's **raw** `keyCode` (NOT re-lowercased), because the old
         *    filter compared `it.keyCode` against the already-lowercased query — a mapping whose
         *    stored keyCode is uppercase was unreachable via a lowercase lookup then, and stays
         *    unreachable now. [getMappingsForKey] lowercases the query key before indexing.
         *  - within a key, later entries win on a direction collision, matching `associateBy`'s
         *    "last wins" behavior. (In practice the storage key is `keyCode:direction`, so the
         *    cache can hold at most one mapping per (keyCode,direction) pair anyway.)
         *
         * @return an immutable map of immutable inner maps, safe to publish and read lock-free.
         */
        internal fun buildByKeyIndex(
            mappings: Collection<ShortSwipeMapping>
        ): Map<String, Map<SwipeDirection, ShortSwipeMapping>> {
            if (mappings.isEmpty()) return emptyMap()
            val grouped = HashMap<String, LinkedHashMap<SwipeDirection, ShortSwipeMapping>>()
            for (m in mappings) {
                grouped.getOrPut(m.keyCode) { LinkedHashMap() }[m.direction] = m
            }
            // Freeze into immutable snapshots (inner maps too) for safe cross-thread publication.
            return grouped.mapValues { (_, inner) -> inner.toMap() }
        }

        // Process-lifetime singleton holding only the applicationContext (see getInstance),
        // so it never leaks an Activity/Service. The reference lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: ShortSwipeCustomizationManager? = null

        /**
         * Get singleton instance.
         */
        fun getInstance(context: Context): ShortSwipeCustomizationManager {
            return instance ?: synchronized(this) {
                instance ?: ShortSwipeCustomizationManager(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }
}
