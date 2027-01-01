package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.json.JSONArray
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.stt.VoicePackTestFixtures.APP_VERSION
import tribixbite.cleverkeys.stt.VoicePackTestFixtures.REGISTRY
import tribixbite.cleverkeys.stt.VoicePackTestFixtures.manifest
import tribixbite.cleverkeys.stt.VoicePackTestFixtures.validPack
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

/**
 * Which installed voice pack is used ([VoicePackManager.activePack]) once the user may choose
 * ([VoicePackManager.choose], [VoicePackChoice]): the chosen pack for a language it lists, the
 * rule without a choice when the chosen pack is gone or cannot run, no pack taking a language it
 * does not list from one that does, one choice per language, and a removal forgetting the choice.
 * Real temp directories and real imports, as `VoicePackManagerTest`.
 */
class VoicePackChoiceTest {

    private lateinit var scratch: File
    private lateinit var root: File
    private lateinit var cache: File
    private lateinit var store: VoicePackChoiceStore.InMemory

    @Before
    fun setUp() {
        scratch = Files.createTempDirectory("ck-voicechoice").toFile()
        root = File(scratch, "files/voicepacks")
        cache = File(scratch, "cache").apply { mkdirs() }
        store = VoicePackChoiceStore.InMemory()
    }

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    private fun manager(registry: SpeechEngineRegistry = REGISTRY) =
        VoicePackManager(root, cache, APP_VERSION, registry, usableSpace = { Long.MAX_VALUE }, choiceStore = store)

    /** Install a pack; its one model file differs by [id] so every pack has its own hash. */
    private fun install(
        id: String,
        name: String,
        vararg languages: String,
        engineId: String = "fake-engine",
        m: VoicePackManager = manager(),
    ) {
        val files = mapOf("model.ort" to id.toByteArray())
        val manifest = manifest(files, id = id, engineId = engineId).put("name", name).put("languages", JSONArray(languages.toList()))
        val result = m.import(ByteArrayInputStream(validPack(manifest = manifest, files = files)))
        assertWithMessage("import of $id").that(result).isInstanceOf(VoicePackManager.ImportResult.Success::class.java)
    }

    private fun VoicePackManager.activeId(language: String?): String? = activePack(language)?.manifest?.id

    // ── The selection rule ──────────────────────────────────────────────────────────────

    @Test
    fun withoutAChoiceTheFirstPackByNameThatListsTheLanguageIsUsed() {
        install("en-b", "English B", "en")
        install("en-a", "English A", "en")
        assertThat(manager().activeId("en")).isEqualTo("en-a")
    }

    @Test
    fun theChosenPackIsUsedForALanguageItLists() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.activeId("en")).isEqualTo("en-b")
        assertWithMessage("a locale tag is read by its language").that(m.activeId("en-US")).isEqualTo("en-b")
        assertThat(m.activeId("en_GB")).isEqualTo("en-b")
        assertWithMessage("another manager over the same store and directory agrees")
            .that(manager().activeId("en")).isEqualTo("en-b")
        assertThat(m.choose("en-a")).isTrue()
        assertWithMessage("the choice can be changed back").that(m.activeId("en")).isEqualTo("en-a")
    }

    @Test
    fun aChosenPackThatIsNotInstalledIsPassedOver() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        store.save(VoicePackChoice(mapOf("en" to "en-gone"), fallback = "en-gone"))
        val m = manager()
        assertThat(m.activeId("en")).isEqualTo("en-a")
        assertWithMessage("and for a language no pack lists").that(m.activeId("fr")).isEqualTo("en-a")
    }

    @Test
    fun aChosenPackForAnEngineThisBuildLacksIsPassedOver() {
        val both = SpeechEngineRegistry(listOf(VoicePackTestFixtures.FakeFactory(), VoicePackTestFixtures.FakeFactory("other-engine")))
        install("en-a", "English A", "en")
        install("en-b", "English B", "en", engineId = "other-engine", m = manager(both))
        assertThat(manager(both).choose("en-b")).isTrue()
        assertThat(manager(both).activeId("en")).isEqualTo("en-b")
        // The same files under a build that has only the first engine.
        val m = manager()
        assertThat(m.unsupportedPacks().map { it.manifest.id }).containsExactly("en-b")
        assertThat(m.activeId("en")).isEqualTo("en-a")
        assertWithMessage("a pack that cannot run cannot be chosen").that(m.choose("en-b")).isFalse()
    }

    @Test
    fun aChosenPackDoesNotTakeALanguageItDoesNotList() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.activeId("de")).isEqualTo("de-c")
        assertThat(m.activeId("de-AT")).isEqualTo("de-c")
        assertThat(m.activeId("en")).isEqualTo("en-b")
    }

    @Test
    fun twoLanguagesKeepTheirOwnChoices() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        install("de-d", "German D", "de")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.choose("de-d")).isTrue()
        assertThat(m.activeId("en")).isEqualTo("en-b")
        assertThat(m.activeId("de")).isEqualTo("de-d")
        assertThat(m.choose("de-c")).isTrue()
        assertWithMessage("changing the German pack leaves the English choice").that(m.activeId("en")).isEqualTo("en-b")
        assertThat(m.activeId("de")).isEqualTo("de-c")
    }

    @Test
    fun aPackForSeveralLanguagesIsChosenForEachAndGivesUpOnlyTheOneTakenFromIt() {
        install("aa-multi", "A multi", "en", "de")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        val m = manager()
        assertThat(m.activeId("en")).isEqualTo("aa-multi")
        assertThat(m.choose("de-c")).isTrue()
        assertThat(m.choose("aa-multi")).isTrue()
        assertThat(m.activeId("en")).isEqualTo("aa-multi")
        assertThat(m.activeId("de")).isEqualTo("aa-multi")
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.activeId("en")).isEqualTo("en-b")
        assertThat(m.activeId("de")).isEqualTo("aa-multi")
    }

    @Test
    fun aLanguageNoPackListsGetsThePackChosenLast() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        val m = manager()
        assertWithMessage("no choice: the first pack, as before").that(m.activeId("fr")).isEqualTo("en-a")
        assertThat(m.activeId(null)).isEqualTo("en-a")
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.activeId("fr")).isEqualTo("en-b")
        assertThat(m.activeId(null)).isEqualTo("en-b")
        assertThat(m.activeId("")).isEqualTo("en-b")
    }

    // ── Removal, refusal, announcements ─────────────────────────────────────────────────

    @Test
    fun removingTheChosenPackForgetsTheChoice() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.remove("en-b")).isTrue()
        assertThat(m.choice()).isEqualTo(VoicePackChoice.EMPTY)
        assertThat(store.load().isEmpty).isTrue()
        assertThat(m.activeId("en")).isEqualTo("en-a")
        // Importing it again does not bring the old choice back.
        install("en-b", "English B", "en", m = m)
        assertThat(m.activeId("en")).isEqualTo("en-a")
        assertThat(m.activeId("fr")).isEqualTo("en-a")
    }

    @Test
    fun removingAnotherPackKeepsTheChoice() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        install("de-d", "German D", "de")
        val m = manager()
        assertThat(m.choose("de-d")).isTrue()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.remove("en-a")).isTrue()
        assertThat(m.activeId("en")).isEqualTo("en-b")
        assertThat(m.remove("en-b")).isTrue()
        assertWithMessage("the German choice outlives the English pack's removal").that(m.activeId("de")).isEqualTo("de-d")
        assertThat(m.choice()).isEqualTo(VoicePackChoice(mapOf("de" to "de-d"), fallback = null))
    }

    @Test
    fun aReplacedPackKeepsItsChoice() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        install("en-b", "English B", "en", m = m) // a new build of the same pack, installed over it
        assertThat(m.activeId("en")).isEqualTo("en-b")
    }

    @Test
    fun aPackThatIsNotInstalledCannotBeChosen() {
        install("en-a", "English A", "en")
        val m = manager()
        assertThat(m.choose("en-b")).isFalse()
        assertThat(m.choose("../en-a")).isFalse()
        assertThat(m.choice().isEmpty).isTrue()
    }

    @Test
    fun aChoiceIsAnnouncedToTheListeners() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        val m = manager()
        var changes = 0
        m.addChangeListener { changes++ }
        assertThat(m.choose("en-b")).isTrue()
        assertThat(changes).isEqualTo(1)
        assertThat(m.choose("en-gone")).isFalse()
        assertWithMessage("a refused choice changes nothing").that(changes).isEqualTo(1)
    }

    // ── The stored form ─────────────────────────────────────────────────────────────────

    @Test
    fun theStoredFormRoundTrips() {
        val choice = VoicePackChoice(mapOf("en" to "en-peel-listen-1", "de" to "de_x-2", "pt-br" to "pt-a"), fallback = "en-peel-listen-1")
        assertThat(choice.encode()).isEqualTo("de=de_x-2,en=en-peel-listen-1,pt-br=pt-a,*=en-peel-listen-1")
        assertThat(VoicePackChoice.decode(choice.encode())).isEqualTo(choice)
        assertThat(VoicePackChoice.EMPTY.encode()).isEmpty()
        assertThat(VoicePackChoice.decode("")).isEqualTo(VoicePackChoice.EMPTY)
        assertThat(VoicePackChoice.decode(null)).isEqualTo(VoicePackChoice.EMPTY)
    }

    @Test
    fun aDamagedStoredFormLosesOnlyItsBadEntries() {
        val decoded = VoicePackChoice.decode("en=en-a,,de,=x,EN=en-b,fr=../../etc,*=..,it=it-a=b,es=es-a")
        assertThat(decoded).isEqualTo(VoicePackChoice(mapOf("en" to "en-a", "es" to "es-a"), fallback = null))
        assertThat(VoicePackChoice.decode("x".repeat(VoicePackChoice.MAX_ENCODED_CHARS + 1))).isEqualTo(VoicePackChoice.EMPTY)
        assertThat(VoicePackChoice.decode("{\"en\":\"en-a\"}")).isEqualTo(VoicePackChoice.EMPTY)
    }

    // ── What the pack list shows ────────────────────────────────────────────────────────

    @Test
    fun onePackOrPacksForDifferentLanguagesShowNoChoice() {
        install("en-a", "English A", "en")
        assertThat(manager().packUsage()).containsExactly("en-a", VoicePackChoice.Usage(emptyList(), canChoose = false))
        install("de-c", "German C", "de")
        assertThat(manager().packUsage().values.toSet()).containsExactly(VoicePackChoice.Usage(emptyList(), canChoose = false))
    }

    @Test
    fun packsThatShareALanguageShowWhichIsUsedAndOfferTheOthers() {
        install("en-a", "English A", "en")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        val m = manager()
        assertThat(m.packUsage()).containsExactly(
            "en-a", VoicePackChoice.Usage(listOf("en"), canChoose = false),
            "en-b", VoicePackChoice.Usage(emptyList(), canChoose = true),
            "de-c", VoicePackChoice.Usage(emptyList(), canChoose = false),
        )
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.packUsage()).containsExactly(
            "en-a", VoicePackChoice.Usage(emptyList(), canChoose = true),
            "en-b", VoicePackChoice.Usage(listOf("en"), canChoose = false),
            "de-c", VoicePackChoice.Usage(emptyList(), canChoose = false),
        )
    }

    @Test
    fun aPackUsedForOneOfItsTwoSharedLanguagesShowsBoth() {
        install("aa-multi", "A multi", "en", "de")
        install("en-b", "English B", "en")
        install("de-c", "German C", "de")
        val m = manager()
        assertThat(m.choose("en-b")).isTrue()
        assertThat(m.packUsage().getValue("aa-multi")).isEqualTo(VoicePackChoice.Usage(listOf("de"), canChoose = true))
        assertThat(m.packUsage().getValue("de-c")).isEqualTo(VoicePackChoice.Usage(emptyList(), canChoose = true))
    }
}
