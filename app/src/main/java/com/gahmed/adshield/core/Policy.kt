package com.gahmed.adshield.core

enum class Verdict { ALLOW, BLOCK, PASS }

/** The owner's rules, then names that must never break, then the lists. */
class Policy(
    private val lists: List<RuleList>,
    private val myAllowed: Set<String>,
    private val myBlocked: Set<String>,
) {
    fun decide(name: String): Verdict {
        // The closest of the owner's rules wins, so "allow a.example.com" works under "block example.com".
        each(name) {
            if (it in myAllowed) return Verdict.ALLOW
            if (it in myBlocked) return Verdict.BLOCK
        }
        each(name) { if (it in ESSENTIAL) return Verdict.ALLOW }
        return if (lists.any { it.blocks(name) }) Verdict.BLOCK else Verdict.PASS
    }

    private inline fun each(name: String, action: (String) -> Unit) {
        var part = name
        while (true) {
            action(part)
            val dot = part.indexOf('.')
            if (dot < 0) return
            part = part.substring(dot + 1)
        }
    }

    companion object {
        /** Notifications (including the MT5 alarm's relay) and Android's "is there internet" checks. */
        val ESSENTIAL: Set<String> = setOf(
            "ntfy.sh",
            "mtalk.google.com",
            "fcm.googleapis.com",
            "firebaseinstallations.googleapis.com",
            "connectivitycheck.gstatic.com",
            "connectivitycheck.android.com",
            "connect.rom.miui.com",
        ) + (1..8).map { "alt$it-mtalk.google.com" }
    }
}
