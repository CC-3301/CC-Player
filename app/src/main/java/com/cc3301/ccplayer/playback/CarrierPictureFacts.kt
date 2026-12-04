package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的帧事实：当前纹理里有没有帧。
 *
 * 纹理换新或屏上不再有可显示的画面（撤帧、换目标、后台切集）时作废，此后收到的第一帧才让
 * 「画面已就位」可能成立。视图矩形是否已按当前比例提交由控制层判，这里不持有摆放副本。
 */
class CarrierPictureFacts {

    /** 当前纹理在作废之后收到过帧。 */
    var hasFrame = false
        private set

    /** 屏上不再有可显示的画面：纹理里那一帧不再算数，要等下一帧。 */
    fun discardFrame() {
        hasFrame = false
    }

    /** 纹理销毁或换成新纹理：纹理里的帧一并作废。 */
    fun textureReplaced() {
        hasFrame = false
    }

    /** 纹理收到一帧。 */
    fun markFrame() {
        hasFrame = true
    }
}
