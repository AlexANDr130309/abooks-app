package app.abooks

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class UpdateTest {
    @get:Rule val folder = TemporaryFolder()
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val json = """{"versionCode":4,"versionName":"1.3","size":3,"sha256":"$hash"}"""

    @Test fun onlyNewerVersionsCanBeOffered() {
        assertNull(Release.newer(json, 4))
        assertNull(Release.newer(json, 5))
        assertEquals("ABooks-4.apk", Release.newer(json, 3)!!.filename)
        assertThrows(IllegalArgumentException::class.java) { Release.newer(json.replace(hash,"bad"),3) }
    }

    @Test fun rejectsIncompleteExtraOrCorruptFiles() {
        val file = folder.newFile()
        val version = Release.newer(json, 3)!!
        for (invalid in listOf("ab", "abcd", "xyz")) {
            assertThrows(IllegalArgumentException::class.java) {
                copyRelease(invalid.byteInputStream(), file, version) {}
            }
        }
        copyRelease("abc".byteInputStream(), file, version) {}
        assertEquals("abc", file.readText())
    }
}
