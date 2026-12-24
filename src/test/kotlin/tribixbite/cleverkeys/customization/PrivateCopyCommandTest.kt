package tribixbite.cleverkeys.customization

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.KeyValue

/**
 * Pure JVM unit tests wiring the #156 "Private Copy" editing action into the
 * Short Swipe Customization command surfaces.
 *
 * Verifies that:
 * - [CommandRegistry] exposes exactly one `copy_private` command in the CLIPBOARD category.
 * - That command name resolves through [KeyValue.getKeyByName] to the
 *   [KeyValue.Editing.COPY_PRIVATE] editing key — the exact contract used by
 *   [CustomShortSwipeExecutor] at execution time.
 * - [AvailableCommand.PRIVATE_COPY] exists and appears in the Clipboard grouping.
 *
 * KeyValue name resolution and Editing extraction are pure bit operations, so
 * these run without any Android dependencies.
 */
class PrivateCopyCommandTest {

    @Test
    fun `clear system clipboard is an opt-in registry command distinct from field clear`() {
        val command = CommandRegistry.getByName("clear_clipboard")!!
        assertThat(command.category).isEqualTo(CommandRegistry.Category.CLIPBOARD)
        assertThat(CommandRegistry.ALL_COMMANDS.filter { it.name == command.name }).hasSize(1)
        assertThat(KeyValue.getKeyByName(command.name).getEditing()).isEqualTo(KeyValue.Editing.CLEAR_CLIPBOARD)
        assertThat(AvailableCommand.fromString(command.name)).isNull()
    }

    // =========================================================================
    // CommandRegistry
    // =========================================================================

    @Test
    fun `CommandRegistry exposes copy_private`() {
        val cmd = CommandRegistry.getByName("copy_private")
        assertThat(cmd).isNotNull()
        assertThat(tribixbite.cleverkeys.EnglishResourceText.string(cmd!!.nameRes)).isEqualTo("Private Copy")
        assertThat(cmd.category).isEqualTo(CommandRegistry.Category.CLIPBOARD)
    }

    @Test
    fun `copy_private appears exactly once in CommandRegistry (no duplicate-name trap)`() {
        val matches = CommandRegistry.ALL_COMMANDS.filter { it.name == "copy_private" }
        assertThat(matches).hasSize(1)
    }

    @Test
    fun `copy_private is searchable by its private keyword`() {
        val results = CommandRegistry.searchRanked("private", tribixbite.cleverkeys.EnglishResourceText)
        assertThat(results.map { it.name }).contains("copy_private")
    }

    @Test
    fun `copy_private resolves via KeyValue to Editing COPY_PRIVATE`() {
        val keyValue = KeyValue.getKeyByName("copy_private")
        assertThat(keyValue).isNotNull()
        assertThat(keyValue!!.getKind()).isEqualTo(KeyValue.Kind.Editing)
        assertThat(keyValue.getEditing()).isEqualTo(KeyValue.Editing.COPY_PRIVATE)
    }

    // =========================================================================
    // AvailableCommand
    // =========================================================================

    @Test
    fun `AvailableCommand includes PRIVATE_COPY with display metadata`() {
        assertThat(AvailableCommand.entries).contains(AvailableCommand.PRIVATE_COPY)
        assertThat(AvailableCommand.PRIVATE_COPY.displayName).isEqualTo("Private Copy")
        assertThat(AvailableCommand.PRIVATE_COPY.description).isNotEmpty()
    }

    @Test
    fun `PRIVATE_COPY is listed under the Clipboard grouping`() {
        val clipboard = AvailableCommand.groupedByCategory()["Clipboard"]
        assertThat(clipboard).isNotNull()
        assertThat(clipboard!!).contains(AvailableCommand.PRIVATE_COPY)
    }

    @Test
    fun `AvailableCommand fromString does not hijack the copy_private registry name`() {
        // The registry name "copy_private" must NOT resolve to any AvailableCommand,
        // so executeCommandByName routes it through CommandRegistry (the working path).
        assertThat(AvailableCommand.fromString("copy_private")).isNull()
    }

    // =========================================================================
    // Palette label step (audit H-30)
    // =========================================================================

    @Test
    fun `a command with its own symbol starts with an empty label so the symbol is used`() {
        // Blank means "the default": the key-font glyph, or the declared symbol.
        assertThat(CommandRegistry.initialPaletteLabel("copy_private", "Private Copy")).isEmpty()
        assertThat(CommandRegistry.initialPaletteLabel("undo", "Undo")).isEmpty()
        for (cmd in CommandRegistry.ALL_COMMANDS) {
            if (KeyValue.getSpecialKeyByName(cmd.name) == null && cmd.symbol.isNullOrEmpty()) continue
            com.google.common.truth.Truth.assertWithMessage(cmd.name)
                .that(CommandRegistry.initialPaletteLabel(cmd.name, "Some Name")).isEmpty()
        }
    }

    @Test
    fun `a command without a symbol starts with its localized name, not its id`() {
        val plain = CommandRegistry.ALL_COMMANDS.filter {
            KeyValue.getSpecialKeyByName(it.name) == null && it.symbol.isNullOrEmpty()
        }
        for (cmd in plain) assertThat(CommandRegistry.initialPaletteLabel(cmd.name, "Einfügen")).isEqualTo("Einf")
        assertThat(CommandRegistry.initialPaletteLabel("no_such_command", "Einfügen")).isEqualTo("Einf")
    }
}
