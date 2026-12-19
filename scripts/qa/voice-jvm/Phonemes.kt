package com.github.csukuangfj.piper.phonemize

fun piperPhonemizeInitialize(context: android.content.Context) {}
fun piperPhonemizeText(text: String, lang: String): Phones? = Phones()
class Phones {
    val numSentences = 1
    fun getPhonemes(i: Int) = intArrayOf(1)
    fun close() {}
}
