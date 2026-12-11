package io.github.romanvht.byedpi.utility

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import io.github.romanvht.byedpi.R
import java.io.File

/**
 * Look of the app on top of the base theme (light, dark or system, set by `app_theme`, which is left alone so
 * settings files stay compatible with the original app):
 *  - style: default or AMOLED (pure black, only in dark mode),
 *  - accent: a palette color, or the one closest to the background picture,
 *  - background: a picture of the user's choice behind every screen, dimmed with the theme's own surface color.
 */
object ThemeUtils {
    private const val TAG = "ThemeUtils"
    private const val BACKGROUND_FILE = "theme_background.jpg"
    private const val MAX_SIDE = 1600
    private const val DEFAULT_DIM = 55

    @Volatile
    private var cached: Pair<Long, Bitmap>? = null

    private fun backgroundFile(context: Context) = File(context.filesDir, BACKGROUND_FILE)

    fun hasBackground(context: Context): Boolean = backgroundFile(context).exists()

    /** Call before the activity inflates its content. */
    fun apply(activity: Activity) {
        val prefs = activity.getPreferences()
        val accent = resolveAccent(activity)

        // Dynamic colors (Android 12+) are the default look. A chosen accent replaces them.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && accent == AccentPalette.DEFAULT) {
            DynamicColors.applyToActivityIfAvailable(activity)
        }
        accentOverlay(accent)?.let { activity.theme.applyStyle(it, true) }
        if (prefs.getStringNotNull("app_theme_style", "default") == "amoled") {
            activity.theme.applyStyle(R.style.ThemeOverlay_ByeDie_Amoled, true)
        }
    }

    private fun resolveAccent(context: Context): String {
        val prefs = context.getPreferences()
        val chosen = prefs.getStringNotNull("app_accent", AccentPalette.DEFAULT)
        if (chosen != AccentPalette.FROM_PICTURE) return chosen
        return if (hasBackground(context)) prefs.getStringNotNull("app_accent_picture", AccentPalette.DEFAULT) else AccentPalette.DEFAULT
    }

    private fun accentOverlay(accent: String): Int? = when (accent) {
        "red" -> R.style.ThemeOverlay_ByeDie_Accent_Red
        "green" -> R.style.ThemeOverlay_ByeDie_Accent_Green
        "orange" -> R.style.ThemeOverlay_ByeDie_Accent_Orange
        "purple" -> R.style.ThemeOverlay_ByeDie_Accent_Purple
        "teal" -> R.style.ThemeOverlay_ByeDie_Accent_Teal
        "pink" -> R.style.ThemeOverlay_ByeDie_Accent_Pink
        "slate" -> R.style.ThemeOverlay_ByeDie_Accent_Slate
        else -> null
    }

    /** Call after the content view is set: puts the picture behind it. */
    fun applyBackground(activity: Activity) {
        val bitmap = loadBackground(activity) ?: return
        val dim = activity.getPreferences().getInt("app_background_dim", DEFAULT_DIM).coerceIn(0, 90)
        val surface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurface, Color.BLACK)
        val scrim = ColorDrawable(Color.argb(dim * 255 / 100, Color.red(surface), Color.green(surface), Color.blue(surface)))
        activity.window.setBackgroundDrawable(LayerDrawable(arrayOf(CenterCropDrawable(bitmap), scrim)))
    }

    private fun loadBackground(context: Context): Bitmap? {
        val file = backgroundFile(context)
        if (!file.exists()) return null
        cached?.takeIf { it.first == file.lastModified() }?.let { return it.second }
        return try {
            BitmapFactory.decodeFile(file.path)?.also { cached = file.lastModified() to it }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot load the background", e)
            null
        }
    }

    /**
     * Stores a downscaled copy of the picture in the app's private files, so it keeps working without access to
     * the original, and remembers the palette color that matches it. Blocks, call from a worker thread.
     */
    fun saveBackground(context: Context, uri: Uri): Boolean {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE * 2) sample *= 2
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return false

            var bitmap = decoded
            val longest = maxOf(bitmap.width, bitmap.height)
            if (longest > MAX_SIDE) {
                val ratio = MAX_SIDE.toFloat() / longest
                bitmap = Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt(), (bitmap.height * ratio).toInt(), true)
            }
            bitmap = rotateByExif(context, uri, bitmap)

            DnsStorage.writeAtomic(backgroundFile(context)) { temp ->
                temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            }
            cached = null
            context.getPreferences().edit { putString("app_accent_picture", accentOf(bitmap)) }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cannot save the background", e)
            false
        }
    }

    fun clearBackground(context: Context) {
        backgroundFile(context).delete()
        cached = null
    }

    private fun accentOf(bitmap: Bitmap): String {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
        val pixels = IntArray(32 * 32)
        small.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        return AccentPalette.fromPixels(pixels)
    }

    /** Photos from a camera are often stored sideways with an orientation tag. */
    private fun rotateByExif(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return bitmap
        val degrees = try {
            context.contentResolver.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
