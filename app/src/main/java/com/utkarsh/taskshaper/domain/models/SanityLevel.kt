package com.utkarsh.taskshaper.domain.models

enum class SanityLevel(val value: Int, val label: String, val emoji: String) {
    GOOD(1, "Good", "😊"),
    BAD(2, "Bad", "😞"),
    NEUTRAL(3, "Neutral", "😐");

    companion object {
        fun fromValue(value: Int): SanityLevel = when (value) {
            1 -> GOOD
            2 -> BAD
            3 -> NEUTRAL
            else -> NEUTRAL
        }
    }
}
