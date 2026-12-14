package org.lineageos.pcroot.core

/** What the person chose for an app that asked for root. The daemon reads only the reply word. */
enum class Choice(val reply: String, val isAllow: Boolean, val isRemembered: Boolean) {
    ALLOW_ALWAYS("allow", true, true),
    ALLOW_ONCE("allow", true, false),
    DENY_ALWAYS("deny", false, true),
    DENY_ONCE("deny", false, false),
}

/** The stored decision for a uid. */
enum class Grant(val word: String) {
    ALLOW("allow"),
    DENY("deny"),
}

/**
 * A stored decision and the package it was given to. The uid alone is not an identity: Android hands the uid of an
 * uninstalled app to the next package that needs one. [packageName] is null for a decision stored before the
 * policy kept it.
 */
data class PolicyEntry(val grant: Grant, val packageName: String? = null)

private val GRANTS_BY_WORD = Grant.values().associateBy { it.word }

fun findGrant(word: String): Grant? = GRANTS_BY_WORD[word]

private val GRANTS_BY_CHOICE = mapOf(Choice.ALLOW_ALWAYS to Grant.ALLOW, Choice.DENY_ALWAYS to Grant.DENY)

/** The grant to store for a choice, or null when the choice is for this time only. */
fun findGrantToRemember(choice: Choice): Grant? = GRANTS_BY_CHOICE[choice]
