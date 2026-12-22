// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import helium314.keyboard.latin.BuildConfig

/** About screen under Settings tab (keeps Settings bottom tab highlighted). */
class CrossAboutActivity : CrossScreen() {
    override val heading = "About"
    override val tab get() = 3

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("About", 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun content() {
        card {
            addView(label("Cross Clipboard", 20f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 13.5f, 0xFF5EB8FF.toInt()), 4)
            addSpaced(label(
                "Cross Clipboard pairs your phone and Windows PC over your local WiFi for encrypted clipboard sync, file & folder transfer, and a customizable keyboard based on HeliBoard.\n\nEverything stays on your local network — no cloud servers.",
                13f, SECONDARY
            ), 10)
        }
        card {
            addView(label("Source & License", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label("Licensed under GPL-3.0-only. Open source on GitHub.", 12.5f, SECONDARY), 6)
            addSpaced(fancyButton("Open GitHub Repository") {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Lokesh-797/Cross-Clipboard")))
                } catch (_: Exception) { }
            }, 12)
        }
    }
}
