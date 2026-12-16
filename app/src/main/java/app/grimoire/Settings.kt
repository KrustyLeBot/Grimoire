package app.grimoire

import android.content.Context

/** Device-only preferences (not synced): they depend on the phone, not on the reader. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var wifiOnlyDownloads: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(v) = prefs.edit().putBoolean("wifi_only", v).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean("keep_screen_on", true)
        set(v) = prefs.edit().putBoolean("keep_screen_on", v).apply()

    /** Pages mode reads right to left (Japanese manga). */
    var rightToLeft: Boolean
        get() = prefs.getBoolean("rtl", false)
        set(v) = prefs.edit().putBoolean("rtl", v).apply()

    var textSize: Int
        get() = prefs.getInt("text_size", 18)
        set(v) = prefs.edit().putInt("text_size", v).apply()

    /** When the library's chapter lists were last checked for new chapters. */
    var libraryCheckedAt: Long
        get() = prefs.getLong("library_checked_at", 0)
        set(v) = prefs.edit().putLong("library_checked_at", v).apply()


    /**
     * Where the readers' menu button sits (books, and manga in Pages mode), as fractions of the free space (0, 1: bottom left).
     * Moved by dragging it.
     */
    var menuButtonX: Float
        get() = prefs.getFloat("menu_button_x", 0f)
        set(v) = prefs.edit().putFloat("menu_button_x", v).apply()

    var menuButtonY: Float
        get() = prefs.getFloat("menu_button_y", 1f)
        set(v) = prefs.edit().putFloat("menu_button_y", v).apply()

    /** The library listed by title (A–Z) rather than by last reading. */
    var librarySortByTitle: Boolean
        get() = prefs.getBoolean("library_sort_title", false)
        set(v) = prefs.edit().putBoolean("library_sort_title", v).apply()

    /** Page colours of the book reader ([app.grimoire.book.BookTheme]); "auto" follows the app. */
    var bookTheme: String
        get() = prefs.getString("book_theme", "auto") ?: "auto"
        set(v) = prefs.edit().putString("book_theme", v).apply()
}
