package app.setmusicplayer.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTest {
    private fun root(json: String) =
        Settings.fromJson(Json.parseToJsonElement("""{"format":1,"playlistSizeRoot":$json}""").jsonObject).playlistSizeRoot

    @Test
    fun `the playlist order's k is rounded to a half, then into 1 to 5`() {
        assertEquals(2.5, root("2.5"), 0.0)
        assertEquals(2.0, root("2"), 0.0)
        assertEquals(3.0, root("2.75"), 0.0) // halves up
        assertEquals(2.5, root("2.7"), 0.0)
        assertEquals(5.0, root("10"), 0.0) // an older 6–10
        assertEquals(1.0, root("0"), 0.0)
        assertEquals(2.0, root("\"3\""), 0.0) // not a number
        assertEquals(2.0, root("true"), 0.0)
        assertEquals(2.5, Settings.fromJson(Settings(playlistSizeRoot = 2.5).toJson()).playlistSizeRoot, 0.0)
    }
}
