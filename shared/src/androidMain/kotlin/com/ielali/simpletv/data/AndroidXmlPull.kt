package com.ielali.simpletv.data

import org.xmlpull.v1.XmlPullParser

/** Android's pull parser as an [XmlPull]: every call goes straight to [parser], unchanged. */
class AndroidXmlPull(private val parser: XmlPullParser) : XmlPull {
    override val eventType: Int get() = parser.eventType
    override val name: String? get() = parser.name
    override val depth: Int get() = parser.depth
    override fun next(): Int = parser.next()
    override fun nextText(): String = parser.nextText()
    override fun getAttributeValue(namespace: String?, name: String): String? = parser.getAttributeValue(namespace, name)
}
