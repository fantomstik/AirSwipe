package com.airswipe.app.data

enum class GestureType(val key: String, val label: String) {
    WAVE_UP("wave_up", "Vẫy lên (✋)"),
    WAVE_DOWN("wave_down", "Vẫy xuống (✋)"),
    WAVE_LEFT("wave_left", "Vẫy trái (✋)"),
    WAVE_RIGHT("wave_right", "Vẫy phải (✋)"),
    THUMB_UP("thumb_up", "Giơ ngón cái — Like (👍)"),
    VICTORY("victory", "Giơ chữ V (✌️)"),
    I_LOVE_YOU("ily", "Ký hiệu ILY (🤟)");
}
