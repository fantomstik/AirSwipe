package com.airswipe.app.data

enum class GestureAction(val label: String) {
    SWIPE_UP("Vuốt lên (lướt tiếp / cuộn xuống)"),
    SWIPE_DOWN("Vuốt xuống (quay lại / cuộn lên)"),
    SWIPE_LEFT("Vuốt trái (lật trang tiếp)"),
    SWIPE_RIGHT("Vuốt phải (lật trang trước)"),
    TAP_CENTER("Chạm giữa màn hình (Phát / Dừng)"),
    DOUBLE_TAP_CENTER("Nhấn đúp giữa (Thả tim)"),
    BACK("Nút Quay lại (Back)"),
    TOGGLE_LOCK("Khóa / Mở khóa cử chỉ tay"),
    NONE("Tắt (không làm gì)");

    companion object {
        fun fromNameOrDefault(name: String?, default: GestureAction): GestureAction {
            return entries.firstOrNull { it.name == name } ?: default
        }
    }
}
