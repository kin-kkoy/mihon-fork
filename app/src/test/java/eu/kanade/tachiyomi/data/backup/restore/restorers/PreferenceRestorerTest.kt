package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreateWorker
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category

class PreferenceRestorerTest {

    private val security = SecurityPreferences(InMemoryPreferenceStore())
    private val sources = SourcePreferences(InMemoryPreferenceStore())
    private val otherSideCategories = InMemoryPreference<Set<String>>("otherside_category_ids", null, emptySet())
    private val store = mockk<PreferenceStore> {
        every { getAll() } returns emptyMap<String, Any>()
        every { getStringSet("otherside_category_ids", any()) } returns otherSideCategories
    }
    private val getCategories = mockk<GetCategories>()
    private val restorer = PreferenceRestorer(mockk(), getCategories, store, security, sources)

    @BeforeEach
    fun setUp() {
        mockkObject(LibraryUpdateWorker.Companion, BackupCreateWorker.Companion)
        every { LibraryUpdateWorker.setupTask(any(), any()) } just runs
        every { BackupCreateWorker.setupTask(any(), any()) } just runs
    }

    @AfterEach
    fun tearDown() = unmockkObject(LibraryUpdateWorker.Companion, BackupCreateWorker.Companion)

    @Test
    fun `a new phone gets the lock, pin and sources`() {
        restoreLock(until = 500, pin = "old", sourceIds = setOf("1"))

        security.otherSideRepressedUntil.get() shouldBe 500
        security.otherSidePinHash.get() shouldBe "old"
        sources.otherSideSourceIds.get() shouldBe setOf("1")
    }

    @Test
    fun `a lock in place is never loosened`() {
        security.otherSideRepressedUntil.set(1000)
        security.otherSidePinHash.set("current")
        sources.otherSideSourceIds.set(setOf("1", "2"))

        restoreLock(until = 0, pin = "", sourceIds = setOf("3"))
        security.otherSideRepressedUntil.get() shouldBe 1000

        restoreLock(until = 500, pin = "other", sourceIds = setOf("3"))
        security.otherSideRepressedUntil.get() shouldBe 1000
        security.otherSidePinHash.get() shouldBe "current"
        sources.otherSideSourceIds.get() shouldBe setOf("1", "2", "3")

        restoreLock(until = 2000, pin = "other", sourceIds = emptySet())
        security.otherSideRepressedUntil.get() shouldBe 2000
    }

    @Test
    fun `OtherSide categories follow their name to the new id`() {
        coEvery { getCategories.await() } returns listOf(
            Category(id = 7, name = "Hidden", order = 0, flags = 0),
            Category(id = 3, name = "Reading", order = 1, flags = 0),
        )

        runBlocking {
            restorer.restoreApp(
                listOf(BackupPreference("otherside_category_ids", StringSetPreferenceValue(setOf("3")))),
                listOf(BackupCategory(name = "Hidden", id = 3), BackupCategory(name = "Reading", id = 4)),
            )
        }

        otherSideCategories.get() shouldBe setOf("7")
    }

    private fun restoreLock(until: Long, pin: String, sourceIds: Set<String>) = runBlocking {
        restorer.restoreApp(
            listOf(
                BackupPreference(security.otherSideRepressedUntil.key(), LongPreferenceValue(until)),
                BackupPreference(security.otherSidePinHash.key(), StringPreferenceValue(pin)),
                BackupPreference(sources.otherSideSourceIds.key(), StringSetPreferenceValue(sourceIds)),
            ),
            backupCategories = null,
        )
    }
}
