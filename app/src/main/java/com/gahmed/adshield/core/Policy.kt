package com.gahmed.adshield.core

enum class Verdict { ALLOW, BLOCK, PASS }

/** The owner's rules, then names that must never break, then the lists. */
class Policy(
    private val lists: List<RuleList>,
    private val myAllowed: Set<String>,
    private val myBlocked: Set<String>,
) {
    class Decision(val verdict: Verdict, val reason: String? = null)

    fun decide(name: String): Verdict = inspect(name).verdict

    fun inspect(name: String): Decision {
        // The closest of the owner's rules wins, so "allow a.example.com" works under "block example.com".
        each(name) {
            if (it in myAllowed) return Decision(Verdict.ALLOW, if (it == name) "you allowed it" else "allowed via $it")
            if (it in myBlocked) return Decision(Verdict.BLOCK, if (it == name) "you blocked it" else "blocked via $it")
        }
        each(name) { if (it in ESSENTIAL) return Decision(Verdict.ALLOW, "essential") }
        val hit = lists.firstOrNull { it.blocks(name) }
        return if (hit != null) Decision(Verdict.BLOCK, hit.name.ifEmpty { "blocklist" }) else Decision(Verdict.PASS, null)
    }

    fun customRuleFor(name: String): Pair<String, Boolean>? {
        each(name) {
            if (it in myAllowed) return it to true
            if (it in myBlocked) return it to false
        }
        return null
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
