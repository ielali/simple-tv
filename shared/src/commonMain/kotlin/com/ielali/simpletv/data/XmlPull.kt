package com.ielali.simpletv.data

/**
 * The calls `XmltvReader` makes on a pull parser, and no more (ADR-035). On Android it is
 * `org.xmlpull.v1.XmlPullParser` behind `AndroidXmlPull`, which forwards each call unchanged, so the
 * TV reads a guide with the same calls in the same order as before. The event numbers are
 * XmlPullParser's own.
 */
interface XmlPull {
    /** The current event: one of the constants below, or another XmlPullParser event. */
    val eventType: Int

    /** The current element's name, on START_TAG and END_TAG. */
    val name: String?

    /** How deep the current element is; the root element is 1. */
    val depth: Int

    /** Moves to the next event and returns it. */
    fun next(): Int

    /** On START_TAG of an element holding only text: that text, leaving the parser on its END_TAG. */
    fun nextText(): String

    /** The attribute's value on START_TAG, or null when the element has none. */
    fun getAttributeValue(namespace: String?, name: String): String?

    companion object {
        const val END_DOCUMENT = 1
        const val START_TAG = 2
        const val END_TAG = 3
    }
}
