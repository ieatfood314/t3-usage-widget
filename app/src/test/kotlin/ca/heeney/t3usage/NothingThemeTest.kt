package ca.heeney.t3usage

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NothingThemeTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Test fun resolvesGlobalSystemNeutralForSolidThemesAndFallbackFrostForTranslucent() {
        val expectedDay = app.getColor(android.R.color.system_neutral1_50)
        val expectedNight = app.getColor(android.R.color.system_neutral1_900)

        Settings.Secure.putInt(app.contentResolver, NothingTheme.SETTING_THEME_STYLE, NothingTheme.STYLE_SOLID)
        assertFalse(NothingTheme.isTranslucent(app))
        val solid = NothingTheme.widgetBackground(app)
        assertEquals("SOLID", solid.styleName)
        assertEquals(expectedDay, solid.day)
        assertEquals(expectedNight, solid.night)

        Settings.Secure.putInt(app.contentResolver, NothingTheme.SETTING_THEME_STYLE, 1)
        assertFalse(NothingTheme.isTranslucent(app))
        val otherSolid = NothingTheme.widgetBackground(app)
        assertEquals("SOLID", otherSolid.styleName)
        assertEquals(expectedDay, otherSolid.day)
        assertEquals(expectedNight, otherSolid.night)

        Settings.Secure.putInt(app.contentResolver, NothingTheme.SETTING_THEME_STYLE, NothingTheme.STYLE_TRANSLUCENT)
        assertTrue(NothingTheme.isTranslucent(app))
        val frost = NothingTheme.widgetBackground(app)
        assertEquals("TRANSLUCENT", frost.styleName)
        assertEquals(0x99FFFFFF.toInt(), frost.day)
        assertEquals(0x85000000.toInt(), frost.night)
    }

    @Test fun resolvesCustomDynamicNeutralAndFrostedBackdropWithAlphaFloor() {
        val dynamicLight = 0xFFFFEDE9.toInt()
        val dynamicDark = 0xFF360E10.toInt()
        val tokens = mapOf(
            (NothingTheme.TOKEN_FROSTED_BACKDROP to false) to 0x5393D2C1,
            (NothingTheme.TOKEN_FROSTED_BACKDROP to true) to 0x8917282A.toInt(),
        )
        val context = TokenContext(app, tokens, systemNeutralDay = dynamicLight, systemNeutralNight = dynamicDark)

        Settings.Secure.putInt(app.contentResolver, NothingTheme.SETTING_THEME_STYLE, NothingTheme.STYLE_SOLID)
        assertFalse(NothingTheme.isTranslucent(context))
        val solidBg = NothingTheme.widgetBackground(context)
        assertEquals("SOLID", solidBg.styleName)
        assertEquals(dynamicLight, solidBg.day)
        assertEquals(dynamicDark, solidBg.night)

        Settings.Secure.putInt(app.contentResolver, NothingTheme.SETTING_THEME_STYLE, NothingTheme.STYLE_TRANSLUCENT)
        assertTrue(NothingTheme.isTranslucent(context))
        val frostBg = NothingTheme.widgetBackground(context)
        assertEquals("TRANSLUCENT", frostBg.styleName)
        // Day token 0x53 is raised to floor 0x99 while preserving exact RGB 93D2C1.
        assertEquals(0x9993D2C1.toInt(), frostBg.day)
        // Night token 0x89 is already above floor 0x85, so it is kept verbatim.
        assertEquals(0x8917282A.toInt(), frostBg.night)
    }

    private class TokenContext(
        base: Context,
        private val tokens: Map<Pair<String, Boolean>, Int>,
        private val systemNeutralDay: Int,
        private val systemNeutralNight: Int,
        configuration: Configuration = Configuration(base.resources.configuration),
    ) : ContextWrapper(base) {
        private val res = object : Resources(base.assets, base.resources.displayMetrics, configuration) {
            private val dark get() = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

            override fun getIdentifier(name: String, defType: String?, defPackage: String?): Int {
                if (defPackage == NothingTheme.DYNAMIC_COLOR_PACKAGE && defType == "color" &&
                    name == NothingTheme.TOKEN_FROSTED_BACKDROP
                ) {
                    return FROST_ID
                }
                return super.getIdentifier(name, defType, defPackage)
            }

            override fun getColor(id: Int, theme: Theme?): Int = when (id) {
                android.R.color.system_neutral1_50 -> systemNeutralDay
                android.R.color.system_neutral1_900 -> systemNeutralNight
                FROST_ID -> tokens[NothingTheme.TOKEN_FROSTED_BACKDROP to dark]
                    ?: throw NotFoundException("missing frost")
                else -> super.getColor(id, theme)
            }
        }

        override fun getResources(): Resources = res
        override fun createConfigurationContext(overrideConfiguration: Configuration): Context =
            TokenContext(baseContext, tokens, systemNeutralDay, systemNeutralNight, overrideConfiguration)
    }

    companion object {
        private const val FROST_ID = 0x7E010002
    }
}
